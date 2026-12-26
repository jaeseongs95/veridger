// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.reflection;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.veridger.domain.rule.LifecycleState;
import org.veridger.domain.value.Token;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.CommonCode;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.ResolvableType;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Finds the tools of an adapter bean (its {@code @McpTool} methods) and turns each into a {@link ToolBinding}.
 * Reading annotations of methods and record components is reflection, which stays in this package. The reasons why
 * the tools are bound here and not by Spring AI's callback are in {@link ToolBinding}. Finding the methods uses
 * Spring's {@code MethodIntrospector} and {@code AnnotatedElementUtils}; only what they do not offer is read directly
 * (the record components that carry {@code @CommonCode} and {@code @Choice}).
 */
@Component
public final class ToolBindings {

    private final JsonMapper mapper;

    /**
     * Derives the mapper that binds arguments from the {@code JsonMapper} bean of Spring Boot, stricter than the
     * default: an unknown key, a text where a number is expected and a fraction where a whole number is expected
     * are refused instead of being coerced.
     */
    public ToolBindings(JsonMapper boot) {
        this.mapper = boot.rebuild()
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                // a key that the record keeps for itself (@JsonIgnore) is not an argument either
                .enable(DeserializationFeature.FAIL_ON_IGNORED_PROPERTIES)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
                .build();
    }

    /** The tools of the adapter, one binding per {@code @McpTool} method. */
    public List<ToolBinding> bind(Object adapter) {
        Class<?> target = AopUtils.getTargetClass(adapter);
        Map<Method, McpTool> methods = MethodIntrospector.selectMethods(target,
                (MethodIntrospector.MetadataLookup<McpTool>) method -> AnnotatedElementUtils
                        .findMergedAnnotation(method, McpTool.class));
        List<ToolBinding> bindings = new ArrayList<>();
        methods.forEach((method, tool) -> bindings.add(binding(adapter, AopUtils.selectInvocableMethod(method,
                adapter.getClass()), tool.name())));
        return bindings;
    }

    private ToolBinding binding(Object adapter, Method method, String name) {
        List<ToolParameter> parameters = new ArrayList<>();
        List<CodeSlot> codes = new ArrayList<>();
        List<ChoiceSlot> choices = new ArrayList<>();
        for (Parameter parameter : method.getParameters()) {
            McpToolParam declared = parameter.getAnnotation(McpToolParam.class);
            Class<?> raw = ResolvableType.forType(parameter.getParameterizedType()).resolve(Object.class);
            boolean scalar = raw == String.class || raw == Boolean.class || Number.class.isAssignableFrom(raw);
            parameters.add(new ToolParameter(parameter.getName(), declared != null && declared.required(),
                    parameter.getParameterizedType(), !scalar));
            collect(parameter.getName(), parameter.getName(), parameter, parameter.getParameterizedType(), codes,
                    choices);
        }
        return new ToolBinding(name, adapter, method, parameters, codes, choices, mapper);
    }

    private void collect(String parameter, String path, AnnotatedElement element,
            java.lang.reflect.Type type, List<CodeSlot> codes, List<ChoiceSlot> choices) {
        ResolvableType resolvable = ResolvableType.forType(type);
        Class<?> raw = resolvable.resolve(Object.class);
        boolean list = List.class.isAssignableFrom(raw);
        String here = list ? path + "[]" : path;
        CommonCode code = element.getAnnotation(CommonCode.class);
        if (code != null) {
            codes.add(new CodeSlot(here, code.group(), besides(code)));
        }
        Choice choice = element.getAnnotation(Choice.class);
        if (choice != null) {
            choices.add(new ChoiceSlot(parameter, here, values(choice), choice.readByTheTool()));
        }
        Class<?> inner = list ? resolvable.getGeneric(0).resolve(Object.class) : raw;
        if (inner.isRecord()) {
            collectRecord(parameter, here, inner, codes, choices);
        } else {
            JsonSubTypes subTypes = inner.getAnnotation(JsonSubTypes.class);
            JsonTypeInfo typeInfo = inner.getAnnotation(JsonTypeInfo.class);
            if (subTypes != null && typeInfo != null) {
                // a component of a variant is the place of that variant only: two variants may hold a key of the
                // same name with another meaning (a link and a test case both have a kind, from different code groups)
                String key = WireNames.typeKey(typeInfo);
                for (JsonSubTypes.Type sub : subTypes.value()) {
                    if (sub.name().isEmpty()) {
                        throw new IllegalStateException("a variant of " + inner.getName() + " without a name: "
                                + sub.value().getName());
                    }
                    if (sub.value().isRecord()) {
                        collectRecord(parameter, SlotPath.variant(here, key, sub.name()), sub.value(), codes,
                                choices);
                    }
                }
            }
        }
    }

    private void collectRecord(String parameter, String here, Class<?> recordType, List<CodeSlot> codes,
            List<ChoiceSlot> choices) {
        for (RecordComponent component : recordType.getRecordComponents()) {
            collect(parameter, here + "." + WireNames.of(component), component, component.getGenericType(), codes, choices);
        }
    }

    /** The values that are allowed besides the codes of the group: the wire token (or name) of each enum constant. */
    private static List<String> besides(CommonCode code) {
        Set<String> except = Set.of(code.except());
        return Arrays.stream(code.from()).<Enum<?>>flatMap(type -> Arrays.stream(type.getEnumConstants()))
                .filter(constant -> !except.contains(constant.name())).map(ToolBindings::wireValue).toList();
    }

    private static String wireValue(Enum<?> constant) {
        return constant instanceof Token token ? token.token() : constant.name();
    }

    /** The allowed values of a closed set: fixed literals followed by the wire token (or name) of each enum constant. */
    private static List<String> values(Choice choice) {
        Set<String> values = new LinkedHashSet<>(Arrays.asList(choice.fixed()));
        Set<String> only = Set.of(choice.only());
        for (Class<? extends Enum<?>> type : choice.from()) {
            for (Enum<?> constant : type.getEnumConstants()) {
                boolean wanted = only.isEmpty() || only.contains(constant.name());
                boolean verification = constant instanceof LifecycleState state && state.verification();
                if (wanted && !(verification && choice.verification() == Choice.Verification.EXCLUDED)) {
                    values.add(wireValue(constant));
                }
            }
        }
        if (values.isEmpty()) {
            throw new IllegalStateException("a @Choice that allows nothing: " + Arrays.toString(choice.from()));
        }
        return List.copyOf(values);
    }
}
