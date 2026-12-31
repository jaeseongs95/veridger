// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.LedgerIdConfiguration;
import org.veridger.application.attachment.AttachmentTransferProperties;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.WriteResult;
import org.veridger.application.write.WriteStatus;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.value.Sha256;
import org.veridger.mcp.tool.SuiteTestInput;
import org.veridger.mcp.tool.TestResultInput;
import tools.jackson.databind.json.JsonMapper;

@VeridgerKind("UNIT")
class TestMcpUploadBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String SHA = Sha256.ofText("chunk").hex();

    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();

    @AfterEach
    void close() {
        context.close();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6919")
    @Test
    @DisplayName("the text form of an ingest ticket holds its expiry and not its value")
    void testIngestTicketToStringRedactsToken() {
        TestIngestTickets tickets = new TestIngestTickets(CLOCK, JsonMapper.builder().build(), new SecureRandom());
        TestIngestTickets.Ticket issued = tickets.issue("codex:a", "ing-1", 10L, SHA, NOW.plusSeconds(60));
        assertThat(issued.toString()).contains("expiresAt=").doesNotContain(issued.value());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6778")
    @Test
    void testUploadAnswersCoversClosedRunNullStagedUntilExpiredTicketAndMissingTransferProperties() {
        // no transfer settings, so an answer names no transfer URL
        context.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("test", Map.of("ledger.attachments.directory", "unused")));
        context.registerBean(Clock.class, () -> CLOCK);
        context.registerBean(JsonMapper.class, () -> JsonMapper.builder().build());
        context.registerBean(LedgerIdConfiguration.RANDOM, SecureRandom.class, () -> new SecureRandom());
        context.register(TestIngestTickets.class, TestUploadAnswers.class);
        context.refresh();
        TestUploadAnswers answers = context.getBean(TestUploadAnswers.class);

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
                "backend", List.of("M1"), 1, 1, 0, List.of(), 0, List.of(), 1, 0, 1L, "codex:a", "a", null, null);
        assertThat(answers.answer(noUploadSync).upload()).isNull();

        // Wire input adapters preserve null list and null entries inside lists and map every field.
        assertThat(TestResultInput.inputs(Collections.singletonList(null))).singleElement().isNull();
        assertThat(TestResultInput.inputs(List.of(new TestResultInput("ACME-TC-UNIT-0001", "PASS", false, 1, 12L, "ok",
                Arrays.asList(new TestResultInput.Part("linux", "[1] a", "PASS", true, 7L, "slow"), null)))))
                .containsExactly(new TestResultsCommand.ResultInput("ACME-TC-UNIT-0001", "PASS", false, 1, 12L, "ok",
                        Arrays.asList(new TestResultsCommand.PartInput("linux", "[1] a", "PASS", true, 7L, "slow"), null)));
        assertThat(TestResultInput.inputs(List.of(new TestResultInput("ACME-TC-UNIT-0001", "PASS", null, null, null, null,
                null)))).containsExactly(new TestResultsCommand.ResultInput("ACME-TC-UNIT-0001", "PASS", null, null, null,
                        null, null));
        assertThat(SuiteTestInput.inputs(Collections.singletonList(null))).singleElement().isNull();
    }
}
