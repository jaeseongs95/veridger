// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import org.veridger.application.LedgerApplicationConfiguration;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The items of the text of a specification or a task that test cases check, and how an item is known again. */
@VeridgerKind("UNIT")
class RecordItemsTest {

    private final RecordItems records = new RecordItems(new LedgerApplicationConfiguration().recordItemParser());

    private static String sha256(String text) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8319")
    @Test
    @DisplayName("each entry of a top-level list is an item numbered from 1 across the lists of the text; a nested list is part "
            + "of its entry, and text outside lists, an empty text and none have no item")
    void theEntriesOfTopLevelListsAreTheItems() {
        List<RecordItems.Item> items = records.of("""
                The cart must add up.

                1. The total is the sum of the lines
                   - a line counts its quantity
                   - a removed line counts nothing
                2) Discounts are subtracted

                Notes outside a list are no item.

                * The receipt shows the total
                + It is printed once
                """);

        assertThat(items).extracting(RecordItems.Item::no, RecordItems.Item::text).containsExactly(
                tuple(1, "The total is the sum of the lines - a line counts its quantity - a removed "
                        + "line counts nothing"),
                tuple(2, "Discounts are subtracted"),
                tuple(3, "The receipt shows the total"),
                tuple(4, "It is printed once"));
        assertThat(RecordItems.numbered(items, 2)).map(RecordItems.Item::text).contains("Discounts are subtracted");
        assertThat(RecordItems.numbered(items, 0)).isEmpty();
        assertThat(RecordItems.numbered(items, 5)).isEmpty();
        assertThat(records.of("Only a paragraph, no list.")).isEmpty();
        assertThat(records.of("   ")).isEmpty();
        assertThat(records.of(null)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8320")
    @Test
    @DisplayName("an item is known by the SHA-256 of its text with each run of white space made one space: other white space, "
            + "another mark or another place keeps it, another word does not, and the same text twice is found")
    void anItemIsKnownByItsText() throws NoSuchAlgorithmException {
        RecordItems.Item first = records.of("- The  total\n  is summed").getFirst();
        assertThat(first.text()).isEqualTo("The total is summed");
        assertThat(first.key()).isEqualTo(sha256("The total is summed"));

        List<RecordItems.Item> moved = records.of("1. Discounts apply\n2. The total is summed\n");
        assertThat(moved.get(1).key()).isEqualTo(first.key());
        assertThat(RecordItems.keyed(moved, first.key())).map(RecordItems.Item::no).contains(2);
        assertThat(records.of("* The total is summed up").getFirst().key()).isNotEqualTo(first.key());
        assertThat(RecordItems.keyed(moved, sha256("The total is summed up"))).isEmpty();

        assertThat(RecordItems.repeated(moved)).isEmpty();
        assertThat(RecordItems.repeated(records.of("- Pays\n- Ships\n-  Pays\n"))).contains("Pays");
    }
}
