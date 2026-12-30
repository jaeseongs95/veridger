// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.StringJoiner;
import java.util.function.Function;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The values of a filter that takes several: any of them lets a row through, and none is a filter that is not given. A filter
 * keeps them without repeats and in one order, so that the key of a cursor does not depend on the order an address names them.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class FilterValues {

    /** The texts that are given, without their invisible edges: a null or blank one is no value. */
    public static List<String> given(@Nullable Collection<? extends @Nullable String> raw) {
        return raw == null ? List.of() : raw.stream().map(VisibleText::token).filter(value -> !value.isEmpty())
                .distinct().sorted().toList();
    }

    /** What each given text stands for. */
    public static <T> List<T> parsed(@Nullable Collection<? extends @Nullable String> raw, Function<String, T> parse) {
        return given(raw).stream().map(parse).distinct().toList();
    }

    /** The one value of a caller that takes only one, none when it is absent. */
    public static <T> List<T> one(@Nullable T value) {
        return value == null ? List.of() : List.of(value);
    }

    public static <T extends Comparable<? super T>> List<T> sorted(@Nullable Collection<T> values) {
        return sorted(values, Comparator.naturalOrder());
    }

    public static <T> List<T> sorted(@Nullable Collection<T> values, Comparator<? super T> order) {
        return values == null ? List.of() : values.stream().distinct().sorted(order).toList();
    }

    /**
     * The text of the key of a cursor for a filter, {@code type[name=value, ...]} from names and values in turn, written as a
     * record writes itself. A value of several is given as {@link #shown}.
     */
    public static String key(String type, @Nullable Object... namesAndValues) {
        StringJoiner text = new StringJoiner(", ", type + "[", "]");
        for (int i = 0; i < namesAndValues.length; i += 2) {
            text.add(namesAndValues[i] + "=" + namesAndValues[i + 1]);
        }
        return text.toString();
    }

    /**
     * How the key of a cursor writes the values: nothing and one value are written as a filter of one value writes them, so that a
     * cursor made before a filter took several still leads to its next page.
     */
    public static @Nullable Object shown(List<?> values) {
        if (values.isEmpty()) {
            return null;
        }
        return values.size() == 1 ? values.getFirst() : values;
    }
}
