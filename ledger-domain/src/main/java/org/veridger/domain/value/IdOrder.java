// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.util.Comparator;

/**
 * The order of the ids of the ledger by their number. A number is padded to four digits and grows longer after 9999, so the order
 * of the texts puts 10000 before 2000. Here the part before the number comes first, and then the number: of two numbers with the
 * same part before them, the longer one is the later one.
 */
public final class IdOrder {

    /** Orders ids such as {@code LEDGER-I-0012} and {@code LEDGER-TC-UNIT-0003}. */
    public static final Comparator<String> BY_NUMBER = Comparator.comparing(IdOrder::beforeNumber)
            .thenComparingInt(String::length).thenComparing(Comparator.naturalOrder());

    private IdOrder() {
    }

    private static String beforeNumber(String id) {
        return id.substring(0, id.lastIndexOf('-') + 1);
    }
}
