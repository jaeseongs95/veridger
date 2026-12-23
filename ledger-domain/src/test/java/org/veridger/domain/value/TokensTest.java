// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.Expect;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.rule.AttentionKind;

/** DOM-043: the closed sets parsed by token or by constant name. */
@VeridgerKind("UNIT")
class TokensTest {

    private enum Plain {
        FIRST, SECOND
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2142")
    @DisplayName("DOM-043 closed sets are parsed by token or constant name")
    void tokensParseByNameToo() {
        assertThat(Tokens.parseName("kind", "SECOND", Plain.values())).isEqualTo(Plain.SECOND);
        LedgerException unknown = Expect.invalid(() -> Tokens.parseName("kind", "second", Plain.values()));
        assertThat(((ValidationException) unknown).issues().getFirst().allowed()).containsExactly("FIRST", "SECOND");
        assertThat(((ValidationException) unknown).issues().getFirst().reasonArgs()).containsExactly("second");
        LedgerException none = Expect.invalid(() -> Tokens.parseName("kind", null, Plain.values()));
        assertThat(((ValidationException) none).issues().getFirst().reasonArgs()).containsExactly("null");
        assertThat(Tokens.parseName("kind", "OPEN_WITH_DELIVERABLE", AttentionKind.values()))
                .isEqualTo(AttentionKind.OPEN_WITH_DELIVERABLE);
    }
}
