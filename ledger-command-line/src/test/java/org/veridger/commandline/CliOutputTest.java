// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The target of what a command prints: a notice goes to the standard error where the output has one, and to the output otherwise. */
@VeridgerKind("UNIT")
class CliOutputTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6235")
    @Test
    @DisplayName("an output that has no channel of its own for notices prints them as it prints the rest")
    void aNoticeIsPrintedAsInfoByDefault() {
        List<String> printed = new ArrayList<>();
        CliOutput output = printed::add;

        output.info("done");
        output.warn("went on without the cache");

        assertThat(printed).containsExactly("done", "went on without the cache");
    }
}
