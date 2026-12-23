// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The actions of the owner audit. */
@VeridgerKind("UNIT")
class OwnerActionTest {

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2241")
    void ownerActionsAllFitVarchar20ColumnLimit() {
        for (OwnerAction action : OwnerAction.values()) {
            assertThat(action.name().length()).as(action.name()).isLessThanOrEqualTo(20);
        }
        assertThat(List.of(OwnerAction.values())).contains(
                OwnerAction.OAUTH_CLIENT_ADDED,
                OwnerAction.OAUTH_CLIENT_EDITED,
                OwnerAction.OAUTH_CLIENT_REVOKED,
                OwnerAction.OAUTH_GRANT_ISSUED,
                OwnerAction.OAUTH_GRANT_REVOKED);
    }
}
