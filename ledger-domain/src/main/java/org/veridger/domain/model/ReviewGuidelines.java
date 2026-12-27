// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * One version of what the owner wants a reviewer to follow. The newest version is in effect, and an empty text means that there are no
 * guidelines.
 */
public record ReviewGuidelines(long version, String text, String savedBy, Instant savedAt) {

    /**
     * The longest text in characters (UTF-16 units): what the owner sends is one form, and a form of 2 MB is the most that the
     * web server reads, in which a Korean character takes nine bytes.
     */
    public static final int MAX_LENGTH = 200_000;

    /** How long a part may be in characters: a client cuts off or shortens the answer of a tool that is much longer. */
    public static final int PART_LENGTH = 10_000;

    /** Whether a reviewer has something to read. */
    public boolean inEffect() {
        return !text.isEmpty();
    }

    /**
     * The text in parts of at most {@link #PART_LENGTH} characters, which joined give the text again. A part ends with a line where
     * it can, and never inside a character.
     */
    public List<String> parts() {
        List<String> parts = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int end = endOfPart(start);
            parts.add(text.substring(start, end));
            start = end;
        }
        return parts;
    }

    private int endOfPart(int start) {
        int most = start + PART_LENGTH;
        if (most >= text.length()) {
            return text.length();
        }
        int line = text.lastIndexOf('\n', most - 1);
        if (line >= start) {
            return line + 1;
        }
        return Character.isLowSurrogate(text.charAt(most)) ? most - 1 : most;
    }
}
