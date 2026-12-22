// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.veridger.application.attachment.AttachmentTransferProperties;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.WriteResult;
import org.veridger.application.write.WriteStatus;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.value.Sha256;
import org.veridger.mcp.tool.TestCaseInput;
import org.veridger.mcp.tool.TestRenameInput;
import org.veridger.mcp.tool.TestResultInput;
import tools.jackson.databind.json.JsonMapper;

class TestMcpUploadBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String SHA = Sha256.ofText("chunk").hex();

    @Test
    void testIngestTicketToStringRedactsToken() {
        TestIngestTickets tickets = new TestIngestTickets(CLOCK, JsonMapper.builder().build());
        TestIngestTickets.Ticket issued = tickets.issue("codex:a", "ing-1", 10L, SHA, NOW.plusSeconds(60));
        assertThat(issued.toString()).contains("expiresAt=").doesNotContain(issued.value());
    }

    @Test
    void testUploadAnswersCoversClosedRunNullStagedUntilExpiredTicketAndMissingTransferProperties() {
        TestIngestTickets tickets = new TestIngestTickets(CLOCK, JsonMapper.builder().build());
        ObjectProvider<TestIngestTickets> ticketProvider = new org.springframework.beans.factory.support.StaticListableBeanFactory(
                java.util.Map.of("tickets", tickets)).getBeanProvider(TestIngestTickets.class);
        ObjectProvider<AttachmentTransferProperties> transferProvider = new org.springframework.beans.factory.support.StaticListableBeanFactory()
                .getBeanProvider(AttachmentTransferProperties.class);
        TestUploadAnswers answers = new TestUploadAnswers(ticketProvider, transferProvider, CLOCK);

        // Staged file with valid future expiry and transferProvider returning null -> ticket issued with null transferUrl.
        WriteResult.TestResultsResult.Upload openUpload = new WriteResult.TestResultsResult.Upload("ing-1", 10L, SHA,
                "JUNIT_XML", 0L, TestIngestState.STAGED.name(), NOW.plusSeconds(60));
        WriteResult.TestResultsResult openRun = new WriteResult.TestResultsResult(WriteStatus.COMMITTED, "P1", "M1",
                "ACME-TR-0001", "rk", false, 0, 0, 0, 0, 0, 0, 0, 0, 1L, "codex:a", "a",
                TestRunState.OPEN.name(), openUpload);
        var openOut = answers.answer(openRun);
        var openOutUpload = Objects.requireNonNull(openOut.upload());
        assertThat(openOutUpload.ticket()).isNotNull();
        assertThat(openOutUpload.transferUrl()).isNull();

        // Null stagedUntil, expired stagedUntil, and non-OPEN run -> no ticket issued.
        WriteResult.TestResultsResult.Upload nullUntil = new WriteResult.TestResultsResult.Upload("ing-1", 10L, SHA,
                "JUNIT_XML", 0L, TestIngestState.STAGED.name(), null);
        WriteResult.TestResultsResult.Upload expired = new WriteResult.TestResultsResult.Upload("ing-1", 10L, SHA,
                "JUNIT_XML", 0L, TestIngestState.STAGED.name(), NOW.minusSeconds(1));
        for (WriteResult.TestResultsResult res : List.of(
                new WriteResult.TestResultsResult(WriteStatus.COMMITTED, "P1", "M1", "ACME-TR-0001", "rk",
                        false, 0, 0, 0, 0, 0, 0, 0, 0, 1L, "codex:a", "a", TestRunState.PUBLISHED.name(), openUpload),
                new WriteResult.TestResultsResult(WriteStatus.COMMITTED, "P1", "M1", "ACME-TR-0001", "rk",
                        false, 0, 0, 0, 0, 0, 0, 0, 0, 1L, "codex:a", "a", TestRunState.OPEN.name(), nullUntil),
                new WriteResult.TestResultsResult(WriteStatus.COMMITTED, "P1", "M1", "ACME-TR-0001", "rk",
                        false, 0, 0, 0, 0, 0, 0, 0, 0, 1L, "codex:a", "a", TestRunState.OPEN.name(), expired))) {
            assertThat(Objects.requireNonNull(answers.answer(res).upload()).ticket()).isNull();
        }

        // Sync result with non-STAGED upload and null upload.
        WriteResult.TestSyncResult noUploadSync = new WriteResult.TestSyncResult(WriteStatus.COMMITTED, "P1",
                List.of("M1"), 1, 1, 0, 1, 0, 0, 0, 1L, "codex:a", "a", null);
        assertThat(answers.answer(noUploadSync).upload()).isNull();

        // Wire input adapters preserve null list and null entries inside lists and map v2 fields.
        assertThat(TestRenameInput.inputs(null)).isNull();
        assertThat(TestRenameInput.inputs(List.of(new TestRenameInput("old", "new"))))
                .containsExactly(new TestSyncCommand.RenameInput("old", "new"));
        assertThat(TestRenameInput.inputs(Collections.singletonList(null))).singleElement().isNull();
        assertThat(TestResultInput.inputs(Collections.singletonList(null))).singleElement().isNull();
        assertThat(TestResultInput.inputs(List.of(new TestResultInput("ACME-TC-UNIT-0001", "a.T#one", "PASS", false, 1,
                12L, "ok")))).containsExactly(new TestResultsCommand.ResultInput("ACME-TC-UNIT-0001", "a.T#one", "PASS",
                        false, 1, 12L, "ok"));
        assertThat(TestCaseInput.inputs(Collections.singletonList(null))).singleElement().isNull();
        assertThat(TestCaseInput.inputs(List.of(new TestCaseInput("UNIT", "a.T#one", "Title", "Purpose",
                "Precondition-1", "Steps-1", "Expected-1", "P1", "junit", "src/T.java", List.of("fast", "smoke"),
                Boolean.TRUE)))).containsExactly(new TestSyncCommand.CaseInput("UNIT", "a.T#one", "Title", "Purpose",
                        "Precondition-1", "Steps-1", "Expected-1", "P1", "junit", "src/T.java", List.of("fast", "smoke"),
                        true));
    }
}
