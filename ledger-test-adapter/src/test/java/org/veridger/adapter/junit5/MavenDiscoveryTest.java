// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** What the discovery of a Maven project hands to the java command; the rest needs a real Maven. */
@VeridgerKind("UNIT")
class MavenDiscoveryTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8108")
    @Test
    @DisplayName("Each argument is one line of the argument file, also a tag expression that a pom breaks over several lines")
    void anArgumentKeepsItsLineBreaks() {
        assertThat(MavenDiscovery.argumentText(List.of("-cp", "C:\\a b\\x.jar", "--include-tags=\n  fast\r\n| \"slow\"")))
                .isEqualTo("""
                        "-cp"
                        "C:\\\\a b\\\\x.jar"
                        "--include-tags=\\n  fast\\r\\n| \\"slow\\"\"""");
    }
}
