// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.validation.Between;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;
import org.veridger.domain.value.CodeValue;

/**
 * One stored value of a project attribute ({@code project_attr}). A code value names its code ({@code group} and {@code code}) and
 * is keyed by the code, so a multivalued attribute holds one row per code; any other value is the text {@code text} under the key
 * {@link #SINGLE}. {@code mainFlag} (1) marks the main code of an attribute that has one.
 */
public record ProjectAttrValue(String attr, String key, @Nullable CodeGroup group, @Nullable CodeValue code,
        @Nullable String text, @Between(min = 0, max = 1) int mainFlag) implements SelfConsistent {

    /** The key of the value of an attribute that holds one text value. */
    public static final String SINGLE = "-";

    public ProjectAttrValue {
        Objects.requireNonNull(attr, "attr");
        Objects.requireNonNull(key, "key");
    }

    @Override
    public List<ValidationIssue> inconsistencies() {
        return new Inconsistencies()
                .when((group == null) != (code == null) || (code == null) == (text == null), "value",
                        ValidationReason.MUST_BE_EXACTLY_ONE_OF, "code", "text")
                .when(!Objects.equals(key, code == null ? SINGLE : code.value()), "key", ValidationReason.MUST_MATCH,
                        code == null ? SINGLE : code.value())
                .when(mainFlag == 1 && code == null, "main_flag", ValidationReason.EXISTS_ONLY_FOR, "a code")
                .list();
    }

    /** Whether this is the main code of its attribute. */
    public boolean isMainCode() {
        return mainFlag == 1;
    }

    /** A code value. */
    public static ProjectAttrValue ofCode(String attr, CodeGroup group, CodeValue code, boolean main) {
        return new ProjectAttrValue(attr, code.value(), group, code, null, main ? 1 : 0);
    }

    /** A text value (a flag, a number, a date or a text). */
    public static ProjectAttrValue ofText(String attr, String text) {
        return new ProjectAttrValue(attr, SINGLE, null, null, text, 0);
    }

    /** The value as one text: the code or the text. */
    public String display() {
        return code != null ? code.value() : Objects.requireNonNull(text);
    }
}
