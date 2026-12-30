// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.function.Function;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.VisibleText;

/** The one meaning of a blank text in a filter of a read call (the filter is not given), and of a NULL long text (it is empty). */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class Texts {

    /**
     * The text of a field that may be empty: the row holds NULL for it (no column holds {@code ''}), and the tools show
     * {@code ""} again (a pure function of its argument).
     */
    static String orEmpty(@Nullable String text) {
        return text == null ? "" : text;
    }

    /**
     * The text, or null when it is null or blank (a pure function of its argument). A text with a control character is not blank: it
     * stays, so that the filter refuses it or finds nothing by it and is never dropped.
     */
    static @Nullable String nullIfBlank(@Nullable String text) {
        return VisibleText.token(text).isEmpty() ? null : text;
    }

    /** The filter that the text of a field gives, or null when the text is null or blank: the field then filters nothing. */
    static <T> @Nullable T given(@Nullable String raw, Function<String, T> filter) {
        String text = nullIfBlank(raw);
        return text == null ? null : filter.apply(text);
    }

    /**
     * The text a list or a search of the console looks for, without its invisible edges, or null when none is given; a text of
     * more than {@link SearchService#MAX_KEYWORD_CHARS} characters is refused.
     */
    static @Nullable String searchText(@Nullable String raw) {
        String text = VisibleText.text("q", raw, false, true);
        if (text != null && text.length() > SearchService.MAX_KEYWORD_CHARS) {
            throw ValidationException.invalid("q", ValidationReason.MUST_BE_AT_MOST_CHARS,
                    Integer.toString(SearchService.MAX_KEYWORD_CHARS));
        }
        return text;
    }

    /** The project that a read is of, or a validation failure when none is given. */
    static ProjectId requiredProject(@Nullable String raw) {
        String project = VisibleText.text("project", raw, false, true);
        if (project == null) {
            throw ValidationException.invalid("project", ValidationReason.REQUIRED);
        }
        return ProjectId.of(project);
    }
}
