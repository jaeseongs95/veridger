// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.page;

import java.io.Serial;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.util.ClassUtils;
import tools.jackson.databind.PropertyName;
import tools.jackson.databind.cfg.MapperConfig;
import tools.jackson.databind.introspect.Annotated;
import tools.jackson.databind.introspect.AnnotatedMember;
import tools.jackson.databind.introspect.JacksonAnnotationIntrospector;

/**
 * What a page may read of a record of the model: every component, also one that the responses of the MCP server leave out, and
 * what the record derives from its components ({@code blocks()}, {@code remaining()}), so that a rule stays in one place. Only
 * plain values are taken of the derived ones (a flag, a number, a text, a name of a closed set): a derived record or list could
 * lead back to the record it came from. The hash of a secret stays on the server.
 */
final class PageProperties extends JacksonAnnotationIntrospector {

    @Serial
    private static final long serialVersionUID = 1L;
    private static final String MODEL = "org.veridger.";
    private static final Pattern SECRET_HASH = Pattern.compile("(?:token|secret|code|handoff)Hash");

    @Override
    public boolean hasIgnoreMarker(MapperConfig<?> config, AnnotatedMember member) {
        return SECRET_HASH.matcher(member.getName()).matches()
                || (!isModel(member.getDeclaringClass()) && super.hasIgnoreMarker(config, member));
    }

    @Override
    public @Nullable PropertyName findNameForSerialization(MapperConfig<?> config, Annotated member) {
        return member.getAnnotated() instanceof Method method && derives(method) ? PropertyName.construct(method.getName())
                : super.findNameForSerialization(config, member);
    }

    /** The name of the method itself: as a getter, {@code isText()} would take the place of a component {@code text}. */
    @Override
    public @Nullable String findImplicitPropertyName(MapperConfig<?> config, AnnotatedMember member) {
        return member.getAnnotated() instanceof Method method && derives(method) ? method.getName()
                : super.findImplicitPropertyName(config, member);
    }

    private static boolean isModel(Class<?> type) {
        return type.isRecord() && type.getName().startsWith(MODEL);
    }

    private static boolean derives(Method method) {
        Class<?> owner = method.getDeclaringClass();
        return isModel(owner) && !Modifier.isStatic(method.getModifiers()) && Modifier.isPublic(method.getModifiers())
                && method.getParameterCount() == 0 && plain(method.getReturnType())
                && !"toString".equals(method.getName()) && !"hashCode".equals(method.getName())
                && Arrays.stream(owner.getRecordComponents()).noneMatch(component -> Objects.equals(component.getName(), method.getName()));
    }

    private static boolean plain(Class<?> type) {
        return type == String.class || type == BigDecimal.class || type.isEnum() || (ClassUtils.isPrimitiveOrWrapper(type) && type != void.class);
    }
}
