// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;

@VeridgerKind("INT")
@LedgerServiceTest
class StagedTargetsWidthTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10037")
    @Test
    @DisplayName("The limit on the encoded target milestones of a staged manifest is the width of the column that keeps them")
    void theLimitIsTheWidthOfTheColumn(LedgerAppContext ctx) {
        assertThat(ctx.jdbc().sql("SELECT character_maximum_length FROM information_schema.columns "
                + "WHERE table_schema = current_schema() AND table_name = 'test_ingest' AND column_name = 'target_milestones'")
                .query(Integer.class).single()).isEqualTo(TestSyncOperation.MAX_ENCODED_TARGETS);
    }
}
