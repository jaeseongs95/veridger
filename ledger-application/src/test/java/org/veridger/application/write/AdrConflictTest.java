// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;

/** ADR-45: the refusal of a conditional row write that found another version names the row and both versions. */
@VeridgerKind("UNIT")
class AdrConflictTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1130")
    @Test
    @DisplayName("ADR-45: a row found at another version, or gone (-1), is VERSION_CONFLICT with the entity, the id, the expected and the current version")
    void theConflictNamesBothVersions() {
        ConflictException changed = Rows.versionConflict("adr", "P-ADR-0001", 2, 3);
        assertThat(changed.code()).isEqualTo(ConflictCode.VERSION_CONFLICT);
        assertThat(changed.args()).containsExactly("adr", "P-ADR-0001", "2", "3");
        assertThat(Rows.versionConflict("adr", "P-ADR-0001", 2, -1).args()).containsExactly("adr", "P-ADR-0001", "2", "-1");
    }
}
