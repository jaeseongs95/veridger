// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.util.ArrayList;
import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The words of a command line as the program got them: {@code --} ends the options, and every word after it is an operand,
 * whatever it looks like. Whatever looks at a command line before it is parsed asks here, the light client included.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class CommandWords {

    private static final String END_OF_OPTIONS = "--";

    /** The words in front of {@code --}, which alone can be options; every word where there is no {@code --}. */
    public static List<String> beforeEndOfOptions(String... words) {
        List<String> all = List.of(words);
        int end = all.indexOf(END_OF_OPTIONS);
        return end < 0 ? all : all.subList(0, end);
    }

    /** The operands in their order: the words in front of {@code --} that begin with no {@code --}, and every word after it. */
    public static List<String> operands(String... words) {
        List<String> front = beforeEndOfOptions(words);
        List<String> operands = new ArrayList<>();
        for (String word : front) {
            if (!word.startsWith(END_OF_OPTIONS)) {
                operands.add(word);
            }
        }
        if (front.size() < words.length) {
            operands.addAll(List.of(words).subList(front.size() + 1, words.length));
        }
        return operands;
    }
}
