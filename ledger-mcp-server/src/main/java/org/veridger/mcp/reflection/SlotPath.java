// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.reflection;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The path of a place of a tool's input schema: property names separated by dots, an array item is the name followed
 * by {@code []}. A place that only one variant of a union holds names that variant after the union as
 * {@code {key=name}}, its type key and the name of the variant: {@code ops[]{op=test_case_save}.kind} is the
 * {@code kind} of the {@code test_case_save} operations only, never the {@code kind} of another operation.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SlotPath {

    /** One step of a path: the property, whether it is the item of an array, and the variant it selects, if any. */
    public record Segment(String name, boolean item, @Nullable String typeKey, @Nullable String typeName) {

        /** Whether this step keeps only the variant of the union that its type key names. */
        public boolean selectsVariant() {
            return typeKey != null;
        }
    }

    /** The path of the union at {@code path} narrowed to the variant whose type key {@code key} is {@code name}. */
    public static String variant(String path, String key, String name) {
        return path + "{" + key + "=" + name + "}";
    }

    /** The steps of the path. */
    public static List<Segment> parse(String path) {
        List<Segment> segments = new ArrayList<>();
        for (String text : path.split("\\.", -1)) {
            String property = text;
            String key = null;
            String name = null;
            int open = text.indexOf('{');
            if (open >= 0) {
                int equals = text.indexOf('=', open);
                if (!text.endsWith("}") || equals < 0) {
                    throw new IllegalArgumentException("not a variant step: " + text);
                }
                property = text.substring(0, open);
                key = text.substring(open + 1, equals);
                name = text.substring(equals + 1, text.length() - 1);
            }
            boolean item = property.endsWith("[]");
            segments.add(new Segment(item ? property.substring(0, property.length() - 2) : property, item, key,
                    name));
        }
        return List.copyOf(segments);
    }

    /** Whether the value of the step is the variant that it selects: always true for a step that selects none. */
    static boolean selects(Segment segment, @Nullable String typeName) {
        return !segment.selectsVariant() || Objects.equals(segment.typeName(), typeName);
    }
}
