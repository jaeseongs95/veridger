// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** DOM-044: a field of an edit that is given, cleared or left out. */
@VeridgerKind("UNIT")
class PatchTest {

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2140")
    @DisplayName("DOM-044 patch orNull")
    void patchOrNull() {
        assertThat(Patch.<String>absent().orNull()).isNull();
        assertThat(Patch.set("x").orNull()).isEqualTo("x");
        assertThat(Patch.<String>set(null).orNull()).isNull();
    }
}
