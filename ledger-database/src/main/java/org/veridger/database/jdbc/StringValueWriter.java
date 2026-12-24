// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.jdbc;

import java.util.Set;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.core.convert.TypeDescriptor;
import org.springframework.core.convert.converter.GenericConverter;
import org.springframework.data.convert.WritingConverter;

/** Writing half of the converter pair of a value record that is stored as one text column. */
@NullMarked
@WritingConverter
@RequiredArgsConstructor
final class StringValueWriter<T> implements GenericConverter {

    private final Class<T> type;
    private final Function<T, String> text;

    @Override
    public Set<ConvertiblePair> getConvertibleTypes() {
        return Set.of(new ConvertiblePair(type, String.class));
    }

    @Override
    public @Nullable Object convert(@Nullable Object source, TypeDescriptor sourceType, TypeDescriptor targetType) {
        return source == null ? null : text.apply(type.cast(source));
    }
}
