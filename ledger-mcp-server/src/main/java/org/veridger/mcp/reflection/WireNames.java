// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.reflection;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.lang.reflect.Field;
import java.lang.reflect.RecordComponent;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.util.ReflectionUtils;

/**
 * The keys that Jackson reads for the declarations of a tool. An annotation without a name means the default name of Jackson,
 * not an empty key.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class WireNames {

    /**
     * The key of a record component: the name of its {@code @JsonProperty}, or its own. {@code @JsonProperty} has no record
     * component among its targets, so the compiler leaves it on the field of the component and not on the component.
     */
    static String of(RecordComponent component) {
        Field field = Objects.requireNonNull(
                ReflectionUtils.findField(component.getDeclaringRecord(), component.getName()), component.getName());
        JsonProperty wire = field.getAnnotation(JsonProperty.class);
        return wire == null || wire.value().isEmpty() ? component.getName() : wire.value();
    }

    /** The key that names the variant of a union: the one of its {@code @JsonTypeInfo}, or the default of the kind of name. */
    static String typeKey(JsonTypeInfo union) {
        return union.property().isEmpty() ? union.use().getDefaultPropertyName() : union.property();
    }
}
