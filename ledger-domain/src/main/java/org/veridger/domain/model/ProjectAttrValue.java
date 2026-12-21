// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.value.CodeValue;

/**
 * One stored value of a project attribute ({@code project_attr}). A code value names its code ({@code group} and {@code code}) and
 * is keyed by the code, so a multi-valued attribute holds one row per code; any other value is the text {@code text} under the key
 * {@link #SINGLE}. {@code mainFlag} (1) marks the main code of an attribute that has one.
 */
public record ProjectAttrValue(String attr, String key, @Nullable CodeGroup group, @Nullable CodeValue code,
        @Nullable String text, int mainFlag) {

    /** The key of the value of an attribute that holds one text value. */
    public static final String SINGLE = "-";

    public ProjectAttrValue {
        Objects.requireNonNull(attr, "attr");
        Objects.requireNonNull(key, "key");
        if ((group == null) != (code == null) || (code == null) == (text == null)) {
            throw new IllegalArgumentException("a value is a code or a text");
        }
        if (mainFlag != 0 && mainFlag != 1 || mainFlag == 1 && code == null) {
            throw new IllegalArgumentException("only a code is main, as 0 or 1");
        }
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
