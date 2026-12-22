// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.json;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.JsonDocument;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

/**
 * The one JSON writer and reader of the application: records become snake_case JSON text for the long text
 * columns (history changes, before_data, receipt responses) and are read back into records. Nothing here builds
 * JSON by hand and no generic tree is exposed.
 */
@Component
public final class LedgerJson {

    private final JsonMapper mapper;

    /**
     * Derives the mapper of the ledger from the {@code JsonMapper} bean of Spring Boot: the stored form is
     * snake_case whatever the application configures for its own responses.
     */
    public LedgerJson(JsonMapper boot) {
        this.mapper = boot.rebuild().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();
    }

    public JsonDocument write(Object value) {
        try {
            return JsonDocument.of(mapper.writeValueAsString(value));
        } catch (JacksonException e) {
            throw new InfrastructureException(InfrastructureCode.INTERNAL_ERROR, List.of(), e);
        }
    }

    public <T> T read(JsonDocument document, Class<T> type) {
        return read(document.text(), type);
    }

    /**
     * Reads a text as a {@code type}. The JSON text {@code null} is valid JSON and holds no {@code type}, so it is refused as a
     * text that is not JSON is: the answer is never null.
     */
    public <T> T read(String text, Class<T> type) {
        T value;
        try {
            value = parse(text, type);
        } catch (JacksonException e) {
            throw new InfrastructureException(InfrastructureCode.INTERNAL_ERROR, List.of(), e);
        }
        if (value == null) {
            throw new InfrastructureException(InfrastructureCode.INTERNAL_ERROR, List.of());
        }
        return value;
    }

    /**
     * Reads a stored column back for a computation that must see every row (a plan, an order): the ledger wrote the text, so text
     * that is missing, is not JSON or is not a {@code type} is a damaged row. Skipping it would change the result without a signal,
     * so it is INTEGRITY_VIOLATION naming the row; the caller computes nothing from a part of the rows.
     *
     * @param row the row as an operator finds it, such as {@code history row 42}
     */
    public <T> T readStored(@Nullable String text, Class<T> type, String row) {
        T value;
        try {
            value = parse(text, type);
        } catch (JacksonException e) {
            throw unreadable(row, e);
        }
        if (value == null) {
            throw unreadable(row, null);
        }
        return value;
    }

    /** What the text holds: null for no text and for the JSON text {@code null}. */
    private <T> @Nullable T parse(@Nullable String text, Class<T> type) {
        return text == null ? null : mapper.readValue(text, type);
    }

    private static InfrastructureException unreadable(String row, @Nullable Throwable cause) {
        return new InfrastructureException(InfrastructureCode.INTEGRITY_VIOLATION, List.of("unreadable stored JSON: " + row),
                cause);
    }
}
