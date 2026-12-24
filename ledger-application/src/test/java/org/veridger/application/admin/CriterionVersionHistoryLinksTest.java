// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.CriterionRepository;
import org.veridger.database.repository.CriterionVersionArchiveRepository;
import org.veridger.database.repository.CriterionVersionArchiveRepository.LinkHistoryRow;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import tools.jackson.databind.json.JsonMapper;

/**
 * CVL-18: the links of the history are read from every LINK and UNLINK row of a criterion, without a database. A row whose
 * changes cannot be read is a damaged row, not a row that names no version: the read fails and returns no part of the links.
 */
@VeridgerKind("UNIT")
class CriterionVersionHistoryLinksTest {

    private final CriterionVersionArchiveRepository archive = mock(CriterionVersionArchiveRepository.class);
    private final OwnerAuditWriter audit = mock(OwnerAuditWriter.class);
    private final CriterionVersionLinkService service = new CriterionVersionLinkService(archive,
            mock(CriterionRepository.class), mock(MilestoneRepository.class),
            mock(ProjectPinner.class), audit, new LedgerJson(JsonMapper.builder().build()),
            Clock.fixed(Instant.parse("2026-12-07T09:00:00Z"), ZoneOffset.UTC));

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7600")
    @ParameterizedTest
    @ValueSource(strings = { "not json", "{\"project_version\":[null,", "[\"2.0\"]", "null", "" })
    @DisplayName("CVL-18: a history row whose changes cannot be read as changes fails the read of the links with INTEGRITY_VIOLATION naming the row; the row is not passed over, which would keep the 2.0 link that the damaged UNLINK row may have undone, and nothing is written")
    void aDamagedHistoryRowFailsTheReadOfTheLinks(String damaged) {
        when(archive.linkHistory("p")).thenReturn(List.of(
                new LinkHistoryRow(11, "p", "P-C-1", "LINK", "{\"project_version\":[null,\"2.0\"]}"),
                new LinkHistoryRow(12, "p", "P-C-1", "UNLINK", damaged)));

        assertThatThrownBy(() -> service.historyLinks("p"))
                .isInstanceOfSatisfying(InfrastructureException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(InfrastructureCode.INTEGRITY_VIOLATION);
                    assertThat(failure.args()).singleElement().asString().endsWith("history row 12");
                });
        verifyNoInteractions(audit);
    }
}
