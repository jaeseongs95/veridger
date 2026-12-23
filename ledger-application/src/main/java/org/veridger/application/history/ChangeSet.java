// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.history;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.UtcInstant;

/** The {@code changes} of a history row: field name to [before, after], in the order the fields were added. */
public record ChangeSet(@JsonValue Map<String, Change> entries) {

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public ChangeSet {
        entries = Collections.unmodifiableMap(new LinkedHashMap<>(entries));
    }

    public static ChangeSet empty() {
        return new ChangeSet(Map.of());
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /** Adds a field whatever its values are. */
    public ChangeSet with(String field, @Nullable String before, @Nullable String after) {
        Map<String, Change> copy = new LinkedHashMap<>(entries);
        copy.put(field, new Change(before, after));
        return new ChangeSet(copy);
    }

    /** Adds a field only when the two values differ. */
    public ChangeSet withIfChanged(String field, @Nullable String before, @Nullable String after) {
        return Objects.equals(before, after) ? this : with(field, before, after);
    }

    /** The link kind that the row of a link records (after a LINK, before an UNLINK). */
    public Optional<LinkKind> linkKind() {
        return Optional.ofNullable(entries.get("kind"))
                .flatMap(kind -> Tokens.find(kind.after() != null ? kind.after() : kind.before(), LinkKind.values()));
    }

    public static @Nullable String text(@Nullable Instant instant) {
        return instant == null ? null : new UtcInstant(instant).toString();
    }

    public static @Nullable String text(@Nullable Object value) {
        return value == null ? null : value.toString();
    }
}
