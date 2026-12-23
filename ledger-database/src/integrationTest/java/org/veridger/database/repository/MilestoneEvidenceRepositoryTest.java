// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.Project;

/** The traces of milestones in the history and in the stored batch answers, which the milestone repair reads. The stored answers belong to no project, so the tests of this class share a database of their own. */
@VeridgerKind("INT")
class MilestoneEvidenceRepositoryTest {

    private static final Instant T0 = Instant.parse("2026-12-10T09:00:00.123456Z");

    private static @Nullable LedgerTestContext ctx;
    private static @Nullable JdbcClient jdbc;
    private static @Nullable MilestoneEvidenceRepository evidence;
    private static long nextHistoryId = 1;

    private static LedgerTestContext openContext() {
        LedgerTestContext current = ctx;
        if (current == null) {
            throw new IllegalStateException("ctx");
        }
        return current;
    }

    private static JdbcClient jdbc() {
        return Objects.requireNonNull(jdbc, "jdbc");
    }

    private static MilestoneEvidenceRepository evidence() {
        return Objects.requireNonNull(evidence, "evidence");
    }

    @BeforeAll
    static void openDatabase() {
        LedgerTestContext created = LedgerTestContext.create();
        ctx = created;
        jdbc = created.bean(JdbcClient.class);
        evidence = created.bean(MilestoneEvidenceRepository.class);
    }

    @AfterAll
    static void closeDatabase() {
        if (ctx != null) {
            ctx.close();
        }
    }

    private static Project project() {
        return new Seed(openContext()).project();
    }

    private static long history(String project, String entity, String entityId, String op, String changes, Instant at) {
        long id = 900_000 + nextHistoryId++;
        jdbc().sql("""
                INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, changes, reason,
                                     operation_key, project_id)
                VALUES (:id, :at, 'user:owner', 'ledger_admin', 'DECLARED', :entity, :entityId, :op, :changes,
                        'a reason of the test', :key, :project)
                """).param("id", id).param("at", UtcTime.toDb(at)).param("entity", entity)
                .param("entityId", entityId).param("op", op).param("changes", changes).param("key", UUID.randomUUID().toString())
                .param("project", project).update();
        return id;
    }

    private static String receipt(String operation, String response) {
        String key = UUID.randomUUID().toString();
        jdbc().sql("""
                INSERT INTO request_receipt (operation_key, operation, payload_sha256, author_id, login, response, created_at)
                VALUES (:key, :operation, :sha, 'claude:test', 'ledger_author', :response, :at)
                """).param("key", key).param("operation", operation).param("sha", "a".repeat(64))
                .param("response", response).param("at", UtcTime.toDb(T0)).update();
        return key;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7433")
    @Test
    @DisplayName("the stored answers of a batch that name a milestone are read with their author, key and time; other answers and "
            + "other operations are not")
    void theBatchAnswersThatNameAMilestoneAreRead() {
        String key = receipt("BATCH", "{\"results\":[{\"milestone_id\":\"m1\"}]}");
        receipt("BATCH", "{\"results\":[{\"id\":\"P1-I-0001\"}]}");
        receipt("SAVE", "{\"milestone_id\":\"m2\"}");

        assertThat(evidence().milestoneReceipts()).containsExactly(
                new MilestoneEvidenceRepository.Receipt("claude:test", key, "{\"results\":[{\"milestone_id\":\"m1\"}]}",
                        T0));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7434")
    @Test
    @DisplayName("the mentions of a milestone are the creations and links (with their history row id) of issues, specs, tasks and "
            + "criteria whose changes name one, in the project asked for")
    void theMentionsOfAMilestoneAreRead() {
        String project = project().id().value();
        String other = project().id().value();
        long issue = history(project, "ISSUE", "P-I-1", "CREATE", "{\"milestone\":[null,\"1.0\"]}", T0);
        long criterion = history(project, "CRITERION", "P-C-1", "LINK", "{\"milestone\":[null,\"1.0\"]}", T0.plusSeconds(1));
        history(project, "TASK", "P-T-1", "EDIT", "{\"milestone\":[null,\"1.0\"]}", T0);
        history(project, "SPEC", "P-S-1", "CREATE", "{\"title\":[null,\"x\"]}", T0);
        history(project, "MILESTONE", "m1", "CREATE", "{\"milestone\":[null,\"1.0\"]}", T0);
        history(other, "ISSUE", "Q-I-1", "CREATE", "{\"milestone\":[null,\"1.0\"]}", T0);

        assertThat(evidence().mentions(project)).containsExactlyInAnyOrder(
                new MilestoneEvidenceRepository.Mention(issue, "ISSUE", "P-I-1", "CREATE", "{\"milestone\":[null,\"1.0\"]}",
                        T0),
                new MilestoneEvidenceRepository.Mention(criterion, "CRITERION", "P-C-1", "LINK",
                        "{\"milestone\":[null,\"1.0\"]}", T0.plusSeconds(1)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7435")
    @Test
    @DisplayName("a milestone was created at its first creation row of the project")
    void aMilestoneWasCreatedAtItsFirstCreation() {
        String project = project().id().value();
        history(project, "MILESTONE", "m1", "CREATE", "{}", T0.plusSeconds(5));
        history(project, "MILESTONE", "m1", "CREATE", "{}", T0);
        history(project, "MILESTONE", "m2", "EDIT", "{}", T0);
        history(project().id().value(), "MILESTONE", "m3", "CREATE", "{}", T0);

        assertThat(evidence().creations(project)).containsExactly(entry("m1", T0));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7436")
    @Test
    @DisplayName("the criteria of a project are read with their milestone")
    void theCriteriaOfAProjectAreReadWithTheirMilestone() {
        String project = project().id().value();
        String milestone = project + "|1.0";
        jdbc().sql("INSERT INTO milestone (id, project_id, name, sort_order, status) VALUES (:id, :project, '1.0', 1, 'ACTIVE')")
                .param("id", milestone).param("project", project).update();
        for (String criterion : new String[] {project + "-C-1", project + "-C-2"}) {
            jdbc().sql("INSERT INTO milestone_criterion (id, id_key, project_id, milestone_id, code, state, version, created_by) "
                    + "VALUES (:id, :id, :project, :milestone, :code, 'UNKNOWN', 1, 'user:owner')").param("id", criterion)
                    .param("project", project).param("milestone", milestone).param("code", criterion).update();
        }

        assertThat(evidence().criterionMilestones(project))
                .containsExactlyInAnyOrderEntriesOf(Map.of(project + "-C-1", milestone, project + "-C-2", milestone));
        assertThat(evidence().criterionMilestones(project().id().value())).isEmpty();
    }
}
