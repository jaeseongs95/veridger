// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.veridger.testing.Refusals.refusal;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.AttachmentContext;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestBeans;
import org.veridger.application.support.TestRuns;
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.application.write.TestResultsCommand.UploadInput;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;

/** A case of a file of results that changes after the file was read and before its run is published. */
@VeridgerKind("INT")
@AttachmentContext
class TestIngestPublishRaceTest {

    private static final String MILESTONE = "15.1.0";
    private static final String STAYS = "race::stays";
    private static final String CHANGES = "race::changes";

    /** What happens to the case meanwhile. */
    enum Change {
        SWITCHED_OFF {
            @Override
            void apply(Scenario s, String milestoneId) {
                TestRuns.sync(s, MILESTONE, List.of(TestRuns.test(s, STAYS, false), TestRuns.test(s, CHANGES, true)));
            }
        },
        RETIRED {
            @Override
            void apply(Scenario s, String milestoneId) {
                String id = TestRuns.caseId(s, CHANGES);
                long version = s.bean(TestCaseRepository.class).findCase(s.projectId(), id).orElseThrow().version();
                s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(),
                        s.projectId(), id, version, null, null, null, null, null, null, null, null, null, null, null, null,
                        "RETIRED", null, null, Scenario.REASON));
            }
        },
        UNLINKED {
            @Override
            void apply(Scenario s, String milestoneId) {
                TestRuns.unlink(s, CHANGES, milestoneId);
            }
        };

        abstract void apply(Scenario s, String milestoneId);
    }

    private static TestResultsCommand command(Scenario s, @Nullable UploadInput upload,
            @Nullable String ingestId) {
        return new TestResultsCommand(Scenario.uuid(), s.projectId(), null, MILESTONE, null, "linux", null, upload, ingestId,
                Scenario.REASON);
    }

    private static String line(Scenario s, String title) {
        return "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"" + TestRuns.caseId(s, title)
                + "\",\"outcome\":\"PASS\"}\n";
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10038")
    @ParameterizedTest
    @EnumSource(Change.class)
    @DisplayName("a file whose case is switched off, retired or unlinked after the file was read and before the run is published is refused, and nothing of it is published")
    void aCaseThatChangesBeforeThePublicationIsRefused(Change change, Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.sync(s, MILESTONE, STAYS, CHANGES);
        // an author may take only a passed case out of the milestone
        TestRuns.publish(s, MILESTONE, "PASS", STAYS, CHANGES);
        String actor = s.actorWith("test_upload");
        byte[] bytes = ("{\"format_version\":3,\"kind\":\"header\",\"tool\":\"acme-runner\",\"suite\":\"backend\"}\n"
                + line(s, STAYS) + line(s, CHANGES)).getBytes(StandardCharsets.UTF_8);
        String sha = Sha256.ofBytes(bytes).hex();
        TestSyncService publisher = s.bean(TestSyncService.class);
        TestResultsResult begun = publisher.results(actor,
                command(s, new UploadInput((long) bytes.length, sha, "TEST_NDJSON"), null));
        String ingestId = Objects.requireNonNull(begun.upload()).ingestId();
        s.bean(TestIngestFlow.class).receive(AuthorId.of(actor), ingestId, 0, bytes, sha);
        // the service calls the publisher once the results are resolved, written and sealed: the case changes right there
        TestSyncService changing = mock(TestSyncService.class);
        when(changing.results(any(), any())).thenAnswer(call -> {
            change.apply(s, begun.milestoneId());
            return publisher.results(call.getArgument(0), call.getArgument(1));
        });
        TestIngestService service = TestBeans.assemble(TestIngestService.class, List.of(s.bean(TestIngestSteps.class),
                s.bean(TestIngestStore.class), s.bean(TestIngestProperties.class), changing));

        assertThatThrownBy(() -> service.publish(actor, command(s, null, ingestId))).satisfies(refusal("ingest_id",
                ValidationReason.TEST_CASE_NOT_IN_MILESTONE, TestRuns.caseId(s, CHANGES)));

        assertThat(s.ctx().jdbc().sql("SELECT state FROM test_run WHERE id = ?").param(begun.runId()).query(String.class)
                .single()).isEqualTo("SEALED");
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_run WHERE project_id = ? AND state = 'PUBLISHED'")
                .param(s.projectId()).query(Long.class).single()).isEqualTo(1);
    }
}
