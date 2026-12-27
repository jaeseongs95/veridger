// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Comparator;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The order of milestone names as a person reads release names: a run of ASCII digits is compared by its number, so
 * {@code 1.0.9} comes before {@code 1.0.10} and {@code 9.0.0} before {@code 10.0.0}; every other character is compared as
 * it is. Names that the runs make equal ({@code 1.01} and {@code 1.1}) are told apart by their text, so the order is total and
 * the same names always come out in the same order. The numbering of upgraded milestones ({@code ledger-server-tool migrate}) orders
 * by it the milestones that the ledger holds no record of the creation of; the screens order milestones by their sort order.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class MilestoneNameOrder implements Comparator<String> {

    public static final Comparator<String> ASCENDING = new MilestoneNameOrder();

    @Override
    public int compare(String left, String right) {
        int i = 0;
        int j = 0;
        while (i < left.length() && j < right.length()) {
            if (isDigit(left.charAt(i)) && isDigit(right.charAt(j))) {
                int leftEnd = digitsEnd(left, i);
                int rightEnd = digitsEnd(right, j);
                int byNumber = compareNumbers(left, i, leftEnd, right, j, rightEnd);
                if (byNumber != 0) {
                    return byNumber;
                }
                i = leftEnd;
                j = rightEnd;
            } else {
                int byChar = Character.compare(left.charAt(i), right.charAt(j));
                if (byChar != 0) {
                    return byChar;
                }
                i++;
                j++;
            }
        }
        int byRest = Integer.compare(left.length() - i, right.length() - j);
        return byRest != 0 ? byRest : left.compareTo(right);
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static int digitsEnd(String text, int start) {
        int end = start;
        while (end < text.length() && isDigit(text.charAt(end))) {
            end++;
        }
        return end;
    }

    /** Two runs of digits by their value, of any length: without the leading zeros the longer run is the larger number. */
    private static int compareNumbers(String left, int leftStart, int leftEnd, String right, int rightStart,
            int rightEnd) {
        int l = skipZeros(left, leftStart, leftEnd);
        int r = skipZeros(right, rightStart, rightEnd);
        int byLength = Integer.compare(leftEnd - l, rightEnd - r);
        if (byLength != 0) {
            return byLength;
        }
        for (; l < leftEnd; l++, r++) {
            int byDigit = Character.compare(left.charAt(l), right.charAt(r));
            if (byDigit != 0) {
                return byDigit;
            }
        }
        return 0;
    }

    private static int skipZeros(String text, int start, int end) {
        int at = start;
        while (at < end - 1 && text.charAt(at) == '0') {
            at++;
        }
        return at;
    }
}
