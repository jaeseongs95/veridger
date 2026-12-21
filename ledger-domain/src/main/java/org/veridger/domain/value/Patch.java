// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/** A field of an edit: either not mentioned ({@link Absent}) or set to a value, possibly {@code null} ({@link Set}). */
public sealed interface Patch<T> {

    record Absent<T>() implements Patch<T> {
    }

    record Set<T>(@Nullable T value) implements Patch<T> {
    }

    static <T> Patch<T> absent() {
        return new Absent<>();
    }

    static <T> Patch<T> set(@Nullable T value) {
        return new Set<>(value);
    }

    /** The new value when set, otherwise the current one. */
    default @Nullable T orElse(@Nullable T current) {
        return switch (this) {
            case Absent<T> _ -> current;
            case Set<T> s -> s.value();
        };
    }

    /** The new value when set, otherwise {@code null}: the value of a field that was not mentioned when a row is created. */
    default @Nullable T orNull() {
        return switch (this) {
            case Absent<T> _ -> null;
            case Set<T> s -> s.value();
        };
    }

    default <R> Patch<R> map(Function<@Nullable T, @Nullable R> conversion) {
        return switch (this) {
            case Absent<T> _ -> absent();
            case Set<T> s -> set(conversion.apply(s.value()));
        };
    }

    default boolean mentioned() {
        return this instanceof Set<T>;
    }

    /** True when the patch is set to a value that is not {@code null}. */
    default boolean hasValue() {
        return this instanceof Set<T>(var value) && value != null;
    }
}
