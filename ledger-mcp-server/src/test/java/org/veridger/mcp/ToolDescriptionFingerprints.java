// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.fasterxml.jackson.annotation.JsonRawValue;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.annotation.JsonValue;
import com.tngtech.archunit.core.domain.JavaClass;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.veridger.domain.rule.LifecycleState;
import org.veridger.domain.value.Token;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.CommonCode;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.testing.ArchitectureRules;

/**
 * Computes a deterministic SHA-256 fingerprint for each single-tool {@link ToolAdapter} implementation class.
 *
 * <p>Each fingerprint covers two layers:
 * <ol>
 * <li>The tool adapter's Java source file (UTF-8, line endings normalized to LF for Windows/Linux parity), so any edit to
 * the tool class changes only that tool's fingerprint.</li>
 * <li>The tool's canonical I/O contract: its {@code @McpTool} metadata, parameter types and annotations including
 * {@code @Choice}/{@code @CommonCode}, and the recursive type graph of all referenced input/output records, sealed
 * subtypes, generic wildcards/arrays, and enums. So adding or renaming a field or wire annotation in a shared DTO record
 * (such as {@code ReadOutputs} or {@code SaveFields}) invalidates every tool that exposes that DTO, even if the tool class
 * file itself was untouched. Every runtime annotation of a reachable type is part of it: on the type, on a record component
 * (wherever Java puts it: component, accessor, field, canonical constructor parameter), on an enum constant and on any
 * other annotated method, field or constructor. Annotations that the contract writes in its own form ({@code @JsonProperty}
 * value and required, {@code @JsonInclude} value, ...) are written in general form as soon as they set any other member, so
 * no (de)serialization annotation can be missed because a list forgot it.</li>
 * </ol>
 *
 * <p>The schema that a client is served is not only the reflected contract: the catalog closes its objects, turns the choices
 * and codes into enumerations, adds the response options and wraps the output in the result envelope, for every tool alike.
 * That central processing has one fingerprint of its own ({@link #computeSchemaProcessing}), over the sources of the catalog
 * and the reflection packages and the versions of the libraries that generate the base schema.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ToolDescriptionFingerprints {

    static final Path MAIN_JAVA = Path.of("src", "main", "java");

    /**
     * The resource that records the reviewed fingerprints: {@code <tool>=<SHA-256>} for every tool and
     * {@value #SCHEMA_PROCESSING_KEY} for the central processing. They are not texts of the model, so they stand apart from
     * the message bundles, and only the tests read them.
     */
    static final String RECORDED = "/tool-description-fingerprints.properties";

    /** The key of {@link #RECORDED} that holds the fingerprint of the central processing of the served schema. */
    static final String SCHEMA_PROCESSING_KEY = "catalog.schemaProcessing";

    /** The version catalog of the build, whose library versions decide how the base schema of a tool is generated. */
    static final Path VERSION_CATALOG = Path.of("..", "gradle", "libs.versions.toml");

    /**
     * The packages whose classes turn the schema that Spring AI generates from a tool method into the schema that a client is
     * served: the catalog (closed objects, enumerations of the choices, filled codes, response options, the result envelope,
     * the version marker) and the reflection that finds the choice and code places of a tool.
     */
    static final List<String> SCHEMA_PROCESSING_PACKAGES = List.of("org.veridger.mcp.catalog", "org.veridger.mcp.reflection");

    /** Classes of those packages that do not shape a served schema (the poller only decides when the codes are read again). */
    static final Set<String> NOT_SCHEMA_PROCESSING = Set.of("org.veridger.mcp.catalog.CodeRevisionPoller");

    /** The library versions of the version catalog that generate the base schema and the definitions of the tools. */
    static final List<String> SCHEMA_LIBRARIES = List.of("springAi", "mcpSdk", "jackson");

    private static final Pattern VERSION_LINE = Pattern.compile("([A-Za-z0-9_-]+)\\s*=\\s*\"([^\"]*)\"\\s*(?:#.*)?");

    /** The fingerprints of {@link #RECORDED}, as they were last reviewed. */
    static Properties recorded() throws IOException {
        try (InputStream stream = Objects.requireNonNull(ToolDescriptionFingerprints.class.getResourceAsStream(RECORDED),
                RECORDED)) {
            Properties recorded = new Properties();
            recorded.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
            return recorded;
        }
    }

    /**
     * The source files of the central processing of the served schema below {@link #MAIN_JAVA}, sorted by path: every Java file
     * of {@link #SCHEMA_PROCESSING_PACKAGES} except {@link #NOT_SCHEMA_PROCESSING}. A class added to those packages is part
     * of it without a list to update.
     */
    static List<Path> schemaProcessingSources() throws IOException {
        List<Path> files = new ArrayList<>();
        for (String packageName : SCHEMA_PROCESSING_PACKAGES) {
            Path directory = MAIN_JAVA.resolve(packageName.replace('.', '/'));
            try (Stream<Path> listing = Files.list(directory)) {
                listing.filter(file -> file.getFileName().toString().endsWith(".java"))
                        .filter(file -> !NOT_SCHEMA_PROCESSING.contains(packageName + "."
                                + file.getFileName().toString().replaceFirst("\\.java$", "")))
                        .forEach(files::add);
            }
        }
        files.sort(Comparator.comparing(file -> MAIN_JAVA.relativize(file).toString().replace('\\', '/')));
        return files;
    }

    /**
     * The SHA-256 fingerprint of the central processing of the served schema: the sources of
     * {@link #schemaProcessingSources} (line endings normalized, each under its path relative to {@link #MAIN_JAVA}) and the
     * versions of {@link #SCHEMA_LIBRARIES} in {@link #VERSION_CATALOG}. It changes for every tool at once when the schema that all
     * tools are served changes outside the classes and types of the tools.
     */
    static String computeSchemaProcessing() throws IOException {
        Map<String, String> sources = new LinkedHashMap<>();
        for (Path file : schemaProcessingSources()) {
            sources.put(MAIN_JAVA.relativize(file).toString().replace('\\', '/'),
                    Files.readString(file, StandardCharsets.UTF_8));
        }
        return computeSchemaProcessing(sources, Files.readString(VERSION_CATALOG, StandardCharsets.UTF_8));
    }

    /** The fingerprint of {@link #computeSchemaProcessing()} from explicit sources by path and catalog text. */
    static String computeSchemaProcessing(Map<String, String> sourcesByPath, String versionCatalogText) {
        StringBuilder payload = new StringBuilder("SCHEMA_PROCESSING\n");
        new TreeMap<>(sourcesByPath).forEach((path, source) -> payload.append("SOURCE:").append(path).append('\n')
                .append(normalizeLineEndings(source)).append('\n'));
        Map<String, String> versions = libraryVersions(versionCatalogText);
        for (String library : SCHEMA_LIBRARIES) {
            String version = versions.get(library);
            if (version == null) {
                throw new IllegalStateException("the version catalog declares no version " + library);
            }
            payload.append("LIBRARY:").append(library).append('=').append(version).append('\n');
        }
        return sha256Hex(payload.toString());
    }

    /** The {@code name = "version"} lines of the {@code [versions]} table of a version catalog. */
    private static Map<String, String> libraryVersions(String versionCatalogText) {
        Map<String, String> versions = new HashMap<>();
        boolean inVersions = false;
        for (String line : normalizeLineEndings(versionCatalogText).split("\n")) {
            String trimmed = line.strip();
            if (trimmed.startsWith("[")) {
                inVersions = "[versions]".equals(trimmed);
            } else if (inVersions) {
                Matcher matcher = VERSION_LINE.matcher(trimmed);
                if (matcher.matches()) {
                    versions.put(matcher.group(1), matcher.group(2));
                }
            }
        }
        return versions;
    }

    /** Review-focused failure diagnostic when the central processing of the served schema changed; never the new hash. */
    static String schemaProcessingMismatchMessage(String key) {
        return "The central processing of the schema that every MCP tool is served (the classes of "
                + SCHEMA_PROCESSING_PACKAGES + " or the versions " + SCHEMA_LIBRARIES + " of gradle/libs.versions.toml) "
                + "changed since the descriptions were last reviewed. Read the EN/KO descriptions of every tool against the "
                + "schema it is served now (./gradlew :ledger-mcp-server:inspectToolDescription -Ptool=<name>, and the "
                + "tools/list of a running server) before updating " + key + " in " + RECORDED.substring(1) + ".";
    }

    /** Every concrete production {@link ToolAdapter} class in {@code org.veridger.mcp.tool..}, sorted by {@code @McpTool} name. */
    static Map<String, Class<?>> productionTools() {
        List<Class<?>> classes = ArchitectureRules.productionClasses("org.veridger.mcp.tool").stream()
                .filter(type -> type.isAssignableTo(ToolAdapter.class))
                .filter(type -> !type.isInterface())
                .<Class<?>>map(JavaClass::reflect)
                .sorted(Comparator.comparing(Class::getName))
                .toList();
        Map<String, Class<?>> byName = new TreeMap<>();
        for (Class<?> type : classes) {
            Method method = singleToolMethod(type);
            String name = method.getAnnotation(McpTool.class).name();
            if (byName.put(name, type) != null) {
                throw new IllegalStateException("duplicate MCP tool class for " + name);
            }
        }
        return Collections.unmodifiableMap(byName);
    }

    /** The single {@code @McpTool}-annotated method of a tool adapter class. */
    static Method singleToolMethod(Class<?> adapterClass) {
        List<Method> methods = Arrays.stream(adapterClass.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(McpTool.class))
                .toList();
        if (methods.size() != 1) {
            throw new IllegalStateException(adapterClass.getName() + " must declare exactly one @McpTool method, found "
                    + methods.size());
        }
        return methods.getFirst();
    }

    /** Resolves the Java source path for a top-level class under {@code sourceRoot}. */
    static Path sourceFile(Class<?> adapterClass, Path sourceRoot) {
        String binaryName = adapterClass.getName();
        int nested = binaryName.indexOf('$');
        String topLevel = nested < 0 ? binaryName : binaryName.substring(0, nested);
        String[] segments = topLevel.split("\\.");
        Path path = sourceRoot;
        for (int i = 0; i < segments.length - 1; i++) {
            path = path.resolve(segments[i]);
        }
        return path.resolve(segments[segments.length - 1] + ".java");
    }

    /** Computes the SHA-256 fingerprint of a tool adapter class using its source file under {@code sourceRoot}. */
    static String compute(Class<?> adapterClass, Path sourceRoot) throws IOException {
        Path file = sourceFile(adapterClass, sourceRoot);
        String source = Files.readString(file, StandardCharsets.UTF_8);
        return compute(adapterClass, source);
    }

    /** Computes the SHA-256 fingerprint of a tool adapter class from explicit source text and its reflected I/O contract. */
    static String compute(Class<?> adapterClass, String sourceText) {
        String normalizedSource = normalizeLineEndings(sourceText);
        String contract = canonicalContract(adapterClass);
        String payload = "SOURCE\n" + normalizedSource + "\nCONTRACT\n" + contract;
        return sha256Hex(payload);
    }

    /**
     * All message bundle keys referenced by the tool: its {@code tool.<name>} key, every {@code @McpToolParam}
     * description key, and every {@code @JsonPropertyDescription} key reachable on its input and output types.
     */
    static List<String> messageKeys(Class<?> adapterClass) {
        Method method = singleToolMethod(adapterClass);
        Set<String> keys = new LinkedHashSet<>();
        keys.add(method.getAnnotation(McpTool.class).description());
        Set<Class<?>> visited = new LinkedHashSet<>();
        for (Parameter parameter : method.getParameters()) {
            McpToolParam param = parameter.getAnnotation(McpToolParam.class);
            if (param != null && !param.description().isBlank()) {
                keys.add(param.description());
            }
            collectDescriptionKeys(parameter.getParameterizedType(), visited, keys);
        }
        collectDescriptionKeys(method.getGenericReturnType(), visited, keys);
        return List.copyOf(keys);
    }

    private static void collectDescriptionKeys(Type type, Set<Class<?>> visited, Set<String> keys) {
        if (!(type instanceof Class<?> raw)) {
            switch (type) {
                case ParameterizedType parameterized -> {
                    collectDescriptionKeys(parameterized.getRawType(), visited, keys);
                    for (Type arg : parameterized.getActualTypeArguments()) {
                        collectDescriptionKeys(arg, visited, keys);
                    }
                }
                case WildcardType wildcard -> {
                    for (Type upper : wildcard.getUpperBounds()) {
                        collectDescriptionKeys(upper, visited, keys);
                    }
                    for (Type lower : wildcard.getLowerBounds()) {
                        collectDescriptionKeys(lower, visited, keys);
                    }
                }
                case GenericArrayType array -> collectDescriptionKeys(array.getGenericComponentType(), visited, keys);
                case TypeVariable<?> variable -> {
                    for (Type bound : variable.getBounds()) {
                        collectDescriptionKeys(bound, visited, keys);
                    }
                }
                default -> {
                }
            }
            return;
        }
        if (raw.isArray()) {
            collectDescriptionKeys(raw.getComponentType(), visited, keys);
            return;
        }
        if (!raw.getName().startsWith("org.veridger.") || !visited.add(raw)) {
            return;
        }
        if (raw.isRecord()) {
            for (RecordComponent component : raw.getRecordComponents()) {
                JsonPropertyDescription desc = componentAnnotation(component, JsonPropertyDescription.class);
                if (desc != null && !desc.value().isBlank()) {
                    keys.add(desc.value());
                }
                collectDescriptionKeys(component.getGenericType(), visited, keys);
            }
            return;
        }
        JsonSubTypes subTypes = raw.getAnnotation(JsonSubTypes.class);
        if (subTypes != null) {
            for (JsonSubTypes.Type sub : subTypes.value()) {
                collectDescriptionKeys(sub.value(), visited, keys);
            }
        }
        Class<?>[] permitted = raw.getPermittedSubclasses();
        if (permitted != null) {
            Arrays.stream(permitted).sorted(Comparator.comparing(Class::getName))
                    .forEach(sub -> collectDescriptionKeys(sub, visited, keys));
        }
    }

    /**
     * Review-focused failure diagnostic when a tool's fingerprint changed. Deliberately omits the new SHA-256 so the
     * test output cannot be blindly copy-pasted without inspecting the tool's EN/KO descriptions and live contract.
     */
    static String mismatchMessage(String tool, Class<?> adapterClass) {
        return "MCP tool '" + tool + "' (" + adapterClass.getName() + ") changed since its descriptions were last "
                + "reviewed. Review these keys in BOTH messages/mcp.properties and messages/mcp_ko.properties: "
                + messageKeys(adapterClass) + ". Run './gradlew :ledger-mcp-server:inspectToolDescription -Ptool="
                + tool + "' to inspect the current EN/KO descriptions side by side with the live I/O contract before "
                + "updating " + tool + " in " + RECORDED.substring(1) + ".";
    }

    /** Builds the deterministic canonical representation of the tool's signature, annotations, and recursive I/O types. */
    static String canonicalContract(Class<?> adapterClass) {
        return "CLASS:" + adapterClass.getName() + '\n' + canonicalIoContract(adapterClass);
    }

    /** Builds the canonical I/O contract excluding the adapter class name header (useful for contract mutation proofs). */
    static String canonicalIoContract(Class<?> adapterClass) {
        Method method = singleToolMethod(adapterClass);
        McpTool tool = method.getAnnotation(McpTool.class);
        StringBuilder out = new StringBuilder();
        out.append("TOOL:").append(tool.name())
                .append("|description=").append(tool.description())
                .append("|outputSchema=").append(tool.generateOutputSchema())
                .append('\n');
        Map<String, String> referencedTypes = new LinkedHashMap<>();
        Set<Class<?>> visited = new LinkedHashSet<>();
        for (Parameter parameter : method.getParameters()) {
            McpToolParam param = parameter.getAnnotation(McpToolParam.class);
            out.append("PARAM:").append(parameter.getName())
                    .append("|type=").append(canonicalTypeName(parameter.getParameterizedType()))
                    .append("|required=").append(param != null && param.required())
                    .append("|description=").append(param == null ? "" : param.description())
                    .append('\n');
            appendElementConstraints(out, "PARAM_CONSTRAINT:" + parameter.getName(), parameter);
            collectTypeGraph(parameter.getParameterizedType(), visited, referencedTypes);
        }
        out.append("RETURN:").append(canonicalTypeName(method.getGenericReturnType())).append('\n');
        collectTypeGraph(method.getGenericReturnType(), visited, referencedTypes);
        for (String description : referencedTypes.values()) {
            out.append(description);
        }
        return out.toString();
    }

    static String canonicalTypes(Type root) {
        Map<String, String> referencedTypes = new LinkedHashMap<>();
        collectTypeGraph(root, new LinkedHashSet<>(), referencedTypes);
        return String.join("", referencedTypes.values());
    }

    private static <A extends Annotation> @Nullable A componentAnnotation(RecordComponent component, Class<A> annotationType) {
        A found = component.getAnnotation(annotationType);
        return found != null ? found : component.getAccessor().getAnnotation(annotationType);
    }

    private static void appendElementConstraints(StringBuilder out, String prefix, AnnotatedElement element) {
        Choice choice = element.getAnnotation(Choice.class);
        if (choice != null) {
            out.append(prefix).append("|choice=").append(choiceValues(choice)).append('\n');
        }
        CommonCode code = element.getAnnotation(CommonCode.class);
        if (code != null) {
            out.append(prefix).append("|codeGroup=").append(code.group().name())
                    .append("|fixed=").append(besides(code)).append('\n');
        }
    }

    private static List<String> besides(CommonCode code) {
        Set<String> except = Set.of(code.except());
        return Arrays.stream(code.from()).<Enum<?>>flatMap(type -> Arrays.stream(type.getEnumConstants()))
                .filter(constant -> !except.contains(constant.name()))
                .map(constant -> constant instanceof Token token ? token.token() : constant.name()).toList();
    }

    private static List<String> choiceValues(Choice choice) {
        Set<String> values = new LinkedHashSet<>(Arrays.asList(choice.fixed()));
        Set<String> only = Set.of(choice.only());
        for (Class<? extends Enum<?>> type : choice.from()) {
            for (Enum<?> constant : type.getEnumConstants()) {
                boolean wanted = only.isEmpty() || only.contains(constant.name());
                boolean verification = constant instanceof LifecycleState state && state.verification();
                if (wanted && !(verification && choice.verification() == Choice.Verification.EXCLUDED)) {
                    values.add(constant instanceof Token token ? token.token() : constant.name());
                }
            }
        }
        return List.copyOf(values);
    }

    private static void collectTypeGraph(Type type, Set<Class<?>> visited, Map<String, String> descriptions) {
        if (!(type instanceof Class<?> raw)) {
            switch (type) {
                case ParameterizedType parameterized -> {
                    collectTypeGraph(parameterized.getRawType(), visited, descriptions);
                    for (Type arg : parameterized.getActualTypeArguments()) {
                        collectTypeGraph(arg, visited, descriptions);
                    }
                }
                case WildcardType wildcard -> {
                    for (Type upper : wildcard.getUpperBounds()) {
                        collectTypeGraph(upper, visited, descriptions);
                    }
                    for (Type lower : wildcard.getLowerBounds()) {
                        collectTypeGraph(lower, visited, descriptions);
                    }
                }
                case GenericArrayType array -> collectTypeGraph(array.getGenericComponentType(), visited, descriptions);
                case TypeVariable<?> variable -> {
                    for (Type bound : variable.getBounds()) {
                        collectTypeGraph(bound, visited, descriptions);
                    }
                }
                default -> {
                }
            }
            return;
        }
        if (raw.isArray()) {
            collectTypeGraph(raw.getComponentType(), visited, descriptions);
            return;
        }
        if (!raw.getName().startsWith("org.veridger.") || !visited.add(raw)) {
            return;
        }
        StringBuilder desc = new StringBuilder();
        if (raw.isEnum()) {
            desc.append("ENUM:").append(raw.getName()).append('=');
            List<String> constants = Arrays.stream(raw.getEnumConstants())
                    .map(c -> c instanceof Token token ? ((Enum<?>) c).name() + ":" + token.token() : ((Enum<?>) c).name())
                    .toList();
            desc.append(constants);
            appendAnnotations(desc, "|annotations=", Arrays.asList(raw.getAnnotations()), Map.of());
            desc.append('\n');
            appendMembers(desc, raw);
            descriptions.put(raw.getName(), desc.toString());
            return;
        }
        if (raw.isRecord()) {
            JsonInclude classInclude = raw.getAnnotation(JsonInclude.class);
            desc.append("RECORD:").append(raw.getName())
                    .append("|include=").append(classInclude == null ? "" : classInclude.value().name());
            appendAnnotations(desc, "|annotations=", Arrays.asList(raw.getAnnotations()), written(RECORD_RENDERED, raw::getAnnotation));
            desc.append('\n');
            for (RecordComponent component : raw.getRecordComponents()) {
                JsonProperty jsonProperty = componentAnnotation(component, JsonProperty.class);
                JsonInclude fieldInclude = componentAnnotation(component, JsonInclude.class);
                JsonPropertyDescription jsonDesc = componentAnnotation(component, JsonPropertyDescription.class);
                JsonRawValue rawValue = componentAnnotation(component, JsonRawValue.class);
                JsonIgnore ignore = componentAnnotation(component, JsonIgnore.class);
                JsonUnwrapped unwrapped = componentAnnotation(component, JsonUnwrapped.class);
                JsonValue jsonValue = componentAnnotation(component, JsonValue.class);
                JsonAlias alias = componentAnnotation(component, JsonAlias.class);
                Schema schema = componentAnnotation(component, Schema.class);

                String wireName = jsonProperty == null || jsonProperty.value().isEmpty()
                        ? component.getName()
                        : jsonProperty.value();
                desc.append("  FIELD:").append(component.getName())
                        .append("|json=").append(wireName)
                        .append("|required=").append(jsonProperty != null && jsonProperty.required())
                        .append("|type=").append(canonicalTypeName(component.getGenericType()))
                        .append("|include=").append(fieldInclude == null ? "" : fieldInclude.value().name())
                        .append("|description=").append(jsonDesc == null ? "" : jsonDesc.value());
                if (rawValue != null && rawValue.value()) {
                    desc.append("|rawValue=true");
                }
                if (ignore != null && ignore.value()) {
                    desc.append("|ignored=true");
                }
                if (unwrapped != null && unwrapped.enabled()) {
                    desc.append("|unwrapped=").append(unwrapped.prefix()).append('/').append(unwrapped.suffix());
                }
                if (jsonValue != null && jsonValue.value()) {
                    desc.append("|jsonValue=true");
                }
                if (alias != null && alias.value().length > 0) {
                    desc.append("|aliases=").append(Arrays.asList(alias.value()));
                }
                if (schema != null) {
                    desc.append("|schemaImpl=").append(schema.implementation().getName())
                            .append("|schemaType=").append(schema.type())
                            .append("|schemaDesc=").append(schema.description());
                }
                appendAnnotations(desc, "|annotations=", componentAnnotations(raw, component),
                        written(COMPONENT_RENDERED, known -> componentAnnotation(component, known)));
                desc.append('\n');
                appendElementConstraints(desc, "  FIELD_CONSTRAINT:" + component.getName(), component);
            }
            appendMembers(desc, raw);
            descriptions.put(raw.getName(), desc.toString());
            for (RecordComponent component : raw.getRecordComponents()) {
                collectTypeGraph(component.getGenericType(), visited, descriptions);
            }
            return;
        }
        if (raw.isSealed() || raw.isAnnotationPresent(JsonSubTypes.class)) {
            JsonTypeInfo typeInfo = raw.getAnnotation(JsonTypeInfo.class);
            JsonSubTypes subTypes = raw.getAnnotation(JsonSubTypes.class);
            desc.append("SEALED:").append(raw.getName())
                    .append("|typeProperty=").append(typeInfo == null ? "" : typeInfo.property());
            appendAnnotations(desc, "|annotations=", Arrays.asList(raw.getAnnotations()), written(SEALED_RENDERED, raw::getAnnotation));
            desc.append('\n');
            if (subTypes != null) {
                for (JsonSubTypes.Type sub : subTypes.value()) {
                    desc.append("  SUBTYPE:").append(sub.name()).append('=').append(sub.value().getName()).append('\n');
                }
            }
            Class<?>[] permitted = raw.getPermittedSubclasses();
            if (permitted != null) {
                List<Class<?>> sortedPermitted = Arrays.stream(permitted)
                        .sorted(Comparator.comparing(Class::getName))
                        .toList();
                for (Class<?> sub : sortedPermitted) {
                    desc.append("  PERMITTED:").append(sub.getName()).append('\n');
                }
            }
            appendMembers(desc, raw);
            descriptions.put(raw.getName(), desc.toString());
            if (subTypes != null) {
                for (JsonSubTypes.Type sub : subTypes.value()) {
                    collectTypeGraph(sub.value(), visited, descriptions);
                }
            }
            if (permitted != null) {
                Arrays.stream(permitted).sorted(Comparator.comparing(Class::getName))
                        .forEach(sub -> collectTypeGraph(sub, visited, descriptions));
            }
            return;
        }
        desc.append("TYPE:").append(raw.getName());
        appendAnnotations(desc, "|annotations=", Arrays.asList(raw.getAnnotations()), Map.of());
        desc.append('\n');
        appendMembers(desc, raw);
        descriptions.put(raw.getName(), desc.toString());
    }

    // ------------------------------------------------------------------ annotations in general

    /**
     * The members of the annotations that the lines above already write in their own form, by annotation type. Every other
     * annotation is written in full by {@link #renderAnnotation}. So is an annotation of these types that sets another
     * member to a value that is not its default, for example {@code @JsonProperty(access = READ_ONLY)} or
     * {@code @JsonInclude(content = ...)}. No annotation that can change the JSON (de)serialization of a type is left out
     * because a list forgot it: not {@code @JsonDeserialize}, {@code @JsonSerialize}, {@code @JsonFormat},
     * {@code @JsonCreator}, {@code @JsonIgnoreProperties}, {@code @JsonNaming} or {@code @JsonSetter}, and not those that a
     * later Jackson adds. A type whose annotations were all written already keeps the fingerprint it had.
     */
    private static final Map<Class<? extends Annotation>, Set<String>> COMPONENT_RENDERED = Map.of(
            JsonProperty.class, Set.of("value", "required"),
            JsonInclude.class, Set.of("value"),
            JsonPropertyDescription.class, Set.of("value"),
            JsonRawValue.class, Set.of("value"),
            JsonIgnore.class, Set.of("value"),
            JsonUnwrapped.class, Set.of("enabled", "prefix", "suffix"),
            JsonValue.class, Set.of("value"),
            JsonAlias.class, Set.of("value"),
            Schema.class, Set.of("implementation", "type", "description"));
    private static final Map<Class<? extends Annotation>, Set<String>> RECORD_RENDERED = Map.of(
            JsonInclude.class, Set.of("value"));
    private static final Map<Class<? extends Annotation>, Set<String>> SEALED_RENDERED = Map.of(
            JsonTypeInfo.class, Set.of("property"),
            JsonSubTypes.class, Set.of("value"));
    /** The members of the nested annotations that a written member holds ({@code @JsonSubTypes.Type}: name and class). */
    private static final Map<Class<? extends Annotation>, Set<String>> NESTED_RENDERED = Map.of(
            JsonSubTypes.Type.class, Set.of("name", "value"));

    /**
     * The annotations of a record component wherever Java puts them: on the component, its accessor, its field and the
     * parameter of the canonical constructor (an annotation lands only where its target allows, and Jackson reads all four).
     */
    private static List<Annotation> componentAnnotations(Class<?> record, RecordComponent component) {
        List<Annotation> found = new ArrayList<>(Arrays.asList(component.getAnnotations()));
        found.addAll(Arrays.asList(component.getAccessor().getAnnotations()));
        try {
            found.addAll(Arrays.asList(record.getDeclaredField(component.getName()).getAnnotations()));
            Class<?>[] types = Arrays.stream(record.getRecordComponents()).map(RecordComponent::getType)
                    .toArray(Class<?>[]::new);
            Parameter parameter = record.getDeclaredConstructor(types).getParameters()[indexOf(record, component)];
            found.addAll(Arrays.asList(parameter.getAnnotations()));
        } catch (NoSuchFieldException | NoSuchMethodException impossible) {
            throw new IllegalStateException("a record has a field and a canonical constructor: " + record.getName(),
                    impossible);
        }
        return found;
    }

    private static int indexOf(Class<?> record, RecordComponent component) {
        RecordComponent[] components = record.getRecordComponents();
        for (int i = 0; i < components.length; i++) {
            if (components[i].getName().equals(component.getName())) {
                return i;
            }
        }
        throw new IllegalStateException(component.getName() + " is no component of " + record.getName());
    }

    /**
     * The annotations that a line wrote in its own form, each with the members it wrote: the instance that the line read for
     * each known type (an equal annotation found at another place of the same component counts as the same one).
     */
    private static Map<Annotation, Set<String>> written(Map<Class<? extends Annotation>, Set<String>> known,
            Function<Class<? extends Annotation>, @Nullable Annotation> reader) {
        Map<Annotation, Set<String>> written = new HashMap<>();
        known.forEach((type, members) -> {
            Annotation read = reader.apply(type);
            if (read != null) {
                written.put(read, members);
            }
        });
        return written;
    }

    /**
     * Appends {@code prefix} and the sorted, distinct rendering of every annotation that the line does not already say in
     * full, or nothing when there is none (so a type whose annotations were all written keeps its fingerprint).
     */
    private static void appendAnnotations(StringBuilder out, String prefix, List<Annotation> annotations,
            Map<Annotation, Set<String>> written) {
        Set<String> extra = new TreeSet<>();
        for (Annotation annotation : annotations) {
            if (!saidInFull(annotation, written.get(annotation))) {
                extra.add(renderAnnotation(annotation));
            }
        }
        if (!extra.isEmpty()) {
            out.append(prefix).append(extra);
        }
    }

    private static boolean saidInFull(Annotation annotation, @Nullable Set<String> writtenMembers) {
        if (writtenMembers == null) {
            return false;
        }
        for (Method member : members(annotation.annotationType())) {
            Object value = valueOf(member, annotation);
            if (isDefault(member, value)) {
                continue;
            }
            if (!writtenMembers.contains(member.getName()) || !nestedSaidInFull(value)) {
                return false;
            }
        }
        return true;
    }

    private static boolean nestedSaidInFull(Object value) {
        if (value instanceof Annotation nested) {
            return saidInFull(nested, NESTED_RENDERED.get(nested.annotationType()));
        }
        if (value instanceof Annotation[] nested) {
            return Arrays.stream(nested).allMatch(ToolDescriptionFingerprints::nestedSaidInFull);
        }
        return true;
    }

    /**
     * The annotations on the members of a type that are not its record components: methods (a {@code @JsonCreator}
     * factory, a {@code @JsonValue} or {@code @JsonAnyGetter} method), fields (the constants of an enum included) and
     * constructors with their parameters. Only members that carry an annotation are written, sorted by their signature.
     */
    private static void appendMembers(StringBuilder out, Class<?> type) {
        Set<String> skippedMethods = new HashSet<>();
        Set<String> skippedFields = new HashSet<>();
        Class<?>[] canonical = null;
        if (type.isRecord()) {
            for (RecordComponent component : type.getRecordComponents()) {
                skippedMethods.add(component.getAccessor().toGenericString());
                skippedFields.add(component.getName());
            }
            canonical = Arrays.stream(type.getRecordComponents()).map(RecordComponent::getType).toArray(Class<?>[]::new);
        }
        TreeMap<String, String> lines = new TreeMap<>();
        for (Method method : type.getDeclaredMethods()) {
            if (method.isSynthetic() || method.isBridge() || skippedMethods.contains(method.toGenericString())) {
                continue;
            }
            memberLine(lines, "METHOD:" + method.toGenericString(), method.getAnnotations(), method.getParameters());
        }
        for (Field field : type.getDeclaredFields()) {
            if (field.isSynthetic() || skippedFields.contains(field.getName())) {
                continue;
            }
            memberLine(lines, "FIELD:" + field.getName(), field.getAnnotations(), new Parameter[0]);
        }
        for (Constructor<?> constructor : type.getDeclaredConstructors()) {
            if (constructor.isSynthetic() || canonical != null && Arrays.equals(constructor.getParameterTypes(), canonical)) {
                continue;
            }
            memberLine(lines, "CONSTRUCTOR:" + constructor.toGenericString(), constructor.getAnnotations(),
                    constructor.getParameters());
        }
        lines.values().forEach(out::append);
    }

    private static void memberLine(Map<String, String> lines, String signature, Annotation[] own, Parameter[] parameters) {
        StringBuilder line = new StringBuilder();
        appendAnnotations(line, "|annotations=", Arrays.asList(own), Map.of());
        for (int i = 0; i < parameters.length; i++) {
            appendAnnotations(line, "|param" + i + "=", Arrays.asList(parameters[i].getAnnotations()), Map.of());
        }
        if (!line.isEmpty()) {
            lines.put(signature, "  MEMBER:" + signature + line + '\n');
        }
    }

    /**
     * One annotation in a form that does not depend on the JDK: the name of its type and, sorted by name, the members whose
     * value is not the default ({@code @a.B(x=1)}); a class is written by its name, an enum constant by its type and name,
     * text in quotes, an array in brackets and a nested annotation in this same form.
     */
    static String renderAnnotation(Annotation annotation) {
        StringBuilder out = new StringBuilder("@").append(annotation.annotationType().getName()).append('(');
        boolean first = true;
        for (Method member : members(annotation.annotationType())) {
            Object value = valueOf(member, annotation);
            if (isDefault(member, value)) {
                continue;
            }
            if (!first) {
                out.append(',');
            }
            first = false;
            out.append(member.getName()).append('=').append(renderValue(value));
        }
        return out.append(')').toString();
    }

    private static List<Method> members(Class<? extends Annotation> type) {
        return Arrays.stream(type.getDeclaredMethods())
                .filter(method -> method.getParameterCount() == 0 && !method.isSynthetic()
                        && !Modifier.isStatic(method.getModifiers()))
                .sorted(Comparator.comparing(Method::getName))
                .toList();
    }

    private static Object valueOf(Method member, Annotation annotation) {
        try {
            member.setAccessible(true);
            return member.invoke(annotation);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot read " + member + " of " + annotation.annotationType().getName(), e);
        }
    }

    private static boolean isDefault(Method member, Object value) {
        Object fallback = member.getDefaultValue();
        return fallback != null && Objects.deepEquals(value, fallback);
    }

    private static String renderValue(@Nullable Object value) {
        return switch (value) {
            case Class<?> type -> type.getName();
            case Enum<?> constant -> constant.getDeclaringClass().getName() + "." + constant.name();
            case String text -> '"' + text.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
            case Annotation nested -> renderAnnotation(nested);
            case Object array when array.getClass().isArray() -> {
                List<String> items = new ArrayList<>();
                for (int i = 0; i < Array.getLength(array); i++) {
                    items.add(renderValue(Array.get(array, i)));
                }
                yield "[" + String.join(",", items) + "]";
            }
            case null, default -> String.valueOf(value);
        };
    }

    private static String canonicalTypeName(Type type) {
        return switch (type) {
            case ParameterizedType parameterized -> {
                String args = Arrays.stream(parameterized.getActualTypeArguments())
                        .map(ToolDescriptionFingerprints::canonicalTypeName)
                        .reduce((a, b) -> a + "," + b)
                        .orElse("");
                yield canonicalTypeName(parameterized.getRawType()) + "<" + args + ">";
            }
            case WildcardType wildcard -> {
                StringBuilder sb = new StringBuilder("?");
                if (wildcard.getLowerBounds().length > 0) {
                    sb.append(" super ").append(canonicalTypeName(wildcard.getLowerBounds()[0]));
                } else if (wildcard.getUpperBounds().length > 0 && wildcard.getUpperBounds()[0] != Object.class) {
                    sb.append(" extends ").append(canonicalTypeName(wildcard.getUpperBounds()[0]));
                }
                yield sb.toString();
            }
            case GenericArrayType array -> canonicalTypeName(array.getGenericComponentType()) + "[]";
            case Class<?> raw -> raw.getName();
            default -> type.getTypeName();
        };
    }

    private static String normalizeLineEndings(String text) {
        return text.replace("\r\n", "\n").replace("\r", "\n");
    }

    private static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by the JVM specification", impossible);
        }
    }
}
