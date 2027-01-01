// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.CatalogService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/** The cursor of the code list when the group it names holds record states and no common code. */
@VeridgerKind("INT")
@LedgerServiceTest
class StateGroupCursorTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWF06")
    @Test
    @DisplayName("a damaged cursor sent with a group of record states is refused, as with any other group, and without one "
            + "the page is empty")
    void aDamagedCursorOfAStateGroupIsRefused(Scenario s) {
        CatalogService catalog = s.bean(CatalogService.class);
        assertThat(catalog.codes(new CatalogService.CodesQuery("ISSUE_STATUS", null, null, null)).items()).isEmpty();

        ValidationException refused = (ValidationException) Expect.failure(
                () -> catalog.codes(new CatalogService.CodesQuery("ISSUE_STATUS", null, null, "garbage")),
                ValidationCode.VALIDATION_FAILED);

        assertThat(Expect.firstIssue(refused).reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED);
    }
}
