// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.gate.ReadGate;
import org.veridger.application.read.AdrReadService;
import org.veridger.application.read.AttentionService;
import org.veridger.application.read.CatalogService;
import org.veridger.application.read.GetWithDetailsService;
import org.veridger.application.read.HistoryService;
import org.veridger.application.read.ListService.CriteriaQuery;
import org.veridger.application.read.ListService.IssueItem;
import org.veridger.application.read.ListService.IssuesQuery;
import org.veridger.application.read.ListService.SpecsQuery;
import org.veridger.application.read.ListService.TasksQuery;
import org.veridger.application.read.McpCatalogReadService;
import org.veridger.application.read.McpDetailReadService;
import org.veridger.application.read.McpQueryReadService;
import org.veridger.application.read.Page;
import org.veridger.application.read.SearchService;
import org.veridger.application.read.StatsService;
import org.veridger.application.read.TestReadService;
import org.veridger.application.read.VerificationReadService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.testing.TestOwners;

/**
 * PG18 regression tests for {@link ReadGate}, {@link McpCatalogReadService}, {@link McpDetailReadService}, and
 * {@link McpQueryReadService}: verifies cross-project {@code mergedInto} masking across {@code get}, {@code issues},
 * and {@code issue}, eliminates {@code taskId} existence/link oracles, and verifies ungranted, wrong-project,
 * expired, and revoked callers are refused with {@code SESSION_NOT_GRANTED} without existence oracles.
 */
@LedgerServiceTest
class ReadGateIsolationRegressionTest {

    private static Map<String, String> issueFieldsIn(String projectId, String title) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("project_id", projectId);
        fields.put("title", title);
        fields.put("category", "ARC");
        fields.put("severity", "P2");
        fields.put("symptom", "symptom of " + title);
        fields.put("root_cause", "cause of " + title);
        return fields;
    }

    private static Map<String, String> taskFieldsIn(String projectId, String title) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("project_id", projectId);
        fields.put("title", title);
        fields.put("purpose", "purpose of " + title);
        fields.put("success_condition", "success of " + title);
        return fields;
    }

    @Test
    @DisplayName("GetService, ListService, and DetailService mask cross-project mergedInto and block cross-project taskId oracles")
    void crossProjectMergedIntoAndTaskIdOracleBlocked(Scenario s) {
        String projA = s.projectId();
        String projB = s.otherProject();
        s.grant(Scenario.AUTHOR, projB, "issue", "spec", "task", "deliverable", "verify");

        SaveService saves = s.bean(SaveService.class);
        TransitionService transitions = s.bean(TransitionService.class);
        LinkService links = s.bean(LinkService.class);

        String issueA1 = saves.save(Scenario.AUTHOR,
                new SaveCommand(Scenario.uuid(), "issue", null, 0L, Fields.of(issueFieldsIn(projA, "A merged to B")),
                        Scenario.REASON)).id();
        String issueA2 = saves.save(Scenario.AUTHOR,
                new SaveCommand(Scenario.uuid(), "issue", null, 0L, Fields.of(issueFieldsIn(projA, "A linked to B task")),
                        Scenario.REASON)).id();
        String issueA3 = saves.save(Scenario.AUTHOR,
                new SaveCommand(Scenario.uuid(), "issue", null, 0L, Fields.of(issueFieldsIn(projA, "A same-proj target")),
                        Scenario.REASON)).id();
        String issueA4 = saves.save(Scenario.AUTHOR,
                new SaveCommand(Scenario.uuid(), "issue", null, 0L, Fields.of(issueFieldsIn(projA, "A merged to A")),
                        Scenario.REASON)).id();
        String taskA1 = saves.save(Scenario.AUTHOR,
                new SaveCommand(Scenario.uuid(), "task", null, 0L, Fields.of(taskFieldsIn(projA, "A local task")),
                        Scenario.REASON)).id();

        String issueB1 = saves.save(Scenario.AUTHOR,
                new SaveCommand(Scenario.uuid(), "issue", null, 0L, Fields.of(issueFieldsIn(projB, "B secret target")),
                        Scenario.REASON)).id();
        String taskB1 = saves.save(Scenario.AUTHOR,
                new SaveCommand(Scenario.uuid(), "task", null, 0L, Fields.of(taskFieldsIn(projB, "B secret task")),
                        Scenario.REASON)).id();

        // Cross-project merge (A1 -> B1), same-project merge (A4 -> A3), cross-project link (A2 <-> B-T1), local link (A3 <-> A-T1)
        transitions.transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "issue", issueA1, 1L,
                "MERGED", Scenario.REASON, null, null, issueB1));
        transitions.transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "issue", issueA4, 1L,
                "MERGED", Scenario.REASON, null, null, issueA3));
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "issue_task", issueA2, taskB1,
                Scenario.REASON, false));
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "issue_task", issueA3, taskA1,
                Scenario.REASON, false));

        String readerA = s.actorWith("read");
        String readerAB = s.actorWith("read");
        s.grant(readerAB, projB, "read");

        McpDetailReadService detailReads = s.bean(McpDetailReadService.class);
        McpCatalogReadService catalogReads = s.bean(McpCatalogReadService.class);

        // 1. readerA (only projA): DetailService, GetService (with & without details), and ListService mask B1 to null while keeping A3
        assertThat(detailReads.issue(readerA, issueA1).detail().mergedInto()).isNull();
        assertThat(detailReads.issue(readerA, issueA4).detail().mergedInto()).isEqualTo(issueA3);

        GetWithDetailsService.Detailed getNoDetails = detailReads.get(readerA, List.of(issueA1, issueA4, issueB1), false);
        assertThat(getNoDetails.result().notFound()).containsExactly(issueB1);
        assertThat(getNoDetails.result().items()).hasSize(2);
        assertThat(getNoDetails.result().items().get(0).id()).isEqualTo(issueA1);
        assertThat(getNoDetails.result().items().get(0).mergedInto()).isNull();
        assertThat(getNoDetails.result().items().get(1).id()).isEqualTo(issueA4);
        assertThat(getNoDetails.result().items().get(1).mergedInto()).isEqualTo(issueA3);

        GetWithDetailsService.Detailed getWithDetails = detailReads.get(readerA, List.of(issueA1, issueA4), true);
        assertThat(getWithDetails.result().items().get(0).mergedInto()).isNull();
        assertThat(Objects.requireNonNull(getWithDetails.details()).issues().getFirst().mergedInto()).isNull();
        assertThat(getWithDetails.result().items().get(1).mergedInto()).isEqualTo(issueA3);

        Page<IssueItem> listedA = catalogReads.issues(readerA,
                new IssuesQuery(projA, null, null, null, null, null, null, null, null, null, 50, null));
        Map<String, @Nullable String> mergedByIdA = new LinkedHashMap<>();
        listedA.items().forEach(item -> mergedByIdA.put(item.id(), item.mergedInto()));
        assertThat(mergedByIdA.get(issueA1)).isNull();
        assertThat(mergedByIdA.get(issueA4)).isEqualTo(issueA3);

        // 2. readerA filtering issues(project=A, taskId=B-T-1) returns an empty page identical to a nonexistent task
        Page<IssueItem> crossTaskPage = catalogReads.issues(readerA,
                new IssuesQuery(projA, null, null, null, null, null, null, null, taskB1, null, 50, null));
        String nonexistentTaskB = taskB1.substring(0, taskB1.lastIndexOf('-') + 1) + "9999";
        Page<IssueItem> missingTaskPage = catalogReads.issues(readerA,
                new IssuesQuery(projA, null, null, null, null, null, null, null, nonexistentTaskB, null, 50, null));
        assertThat(crossTaskPage.items()).isEmpty();
        assertThat(crossTaskPage.truncated()).isFalse();
        assertThat(crossTaskPage.nextCursor()).isNull();
        assertThat(crossTaskPage).isEqualTo(missingTaskPage);

        // Same-project taskId filter still works for readerA
        Page<IssueItem> localTaskPage = catalogReads.issues(readerA,
                new IssuesQuery(projA, null, null, null, null, null, null, null, taskA1, null, 50, null));
        assertThat(localTaskPage.items()).extracting(IssueItem::id).containsExactly(issueA3);

        // 3. readerAB (projA + projB) sees cross-project mergedInto and can filter by taskB1
        assertThat(detailReads.get(readerAB, List.of(issueA1), false).result().items().getFirst().mergedInto())
                .isEqualTo(issueB1);
        Page<IssueItem> listedAB = catalogReads.issues(readerAB,
                new IssuesQuery(projA, null, null, null, null, null, null, null, null, null, 50, null));
        assertThat(listedAB.items()).filteredOn(i -> issueA1.equals(i.id()))
                .singleElement().extracting(IssueItem::mergedInto).isEqualTo(issueB1);
        Page<IssueItem> crossTaskPageAB = catalogReads.issues(readerAB,
                new IssuesQuery(projA, null, null, null, null, null, null, null, taskB1, null, 50, null));
        assertThat(crossTaskPageAB.items()).extracting(IssueItem::id).containsExactly(issueA2);
    }

    @Test
    @DisplayName("ReadGate and MCP read facades refuse ungranted, wrong-project, expired, and revoked callers without existence oracles")
    void readGateEnforcesLiveGrantsAcrossAllMcpReadFacades(Scenario s) {
        String projA = s.projectId();
        String projB = s.otherProject();
        String ghostProject = "no-such-proj-999";

        String readerA = s.actorWith("read");
        String ungranted = s.actorWithoutGrants();

        // Expired grant: issued for 10 seconds, then clock advances past expiry
        GrantService grantService = s.bean(GrantService.class);
        String expiredReader = s.actorWithoutGrants();
        String expiresIso = s.ctx().clock().instant().plus(Duration.ofSeconds(10)).toString();
        grantService.grant(new GrantCommand(expiredReader, projA, List.of("read"), expiresIso, "short grant"),
                TestOwners.OWNER);
        s.ctx().clock().set(s.ctx().clock().instant().plus(Duration.ofSeconds(30)));

        // Revoked grant: issued and then explicitly revoked
        String revokedReader = s.actorWith("read");
        grantService.revoke(new RevokeCommand(revokedReader, projA, "read"), TestOwners.OWNER);

        ReadGate readGate = s.bean(ReadGate.class);
        McpCatalogReadService catalogReads = s.bean(McpCatalogReadService.class);
        McpDetailReadService detailReads = s.bean(McpDetailReadService.class);
        McpQueryReadService queryReads = s.bean(McpQueryReadService.class);

        // Valid readerA succeeds on projA
        ReadGate.ReadSession okSession = readGate.openProjectRead(readerA, projA);
        assertThat(okSession.allowedProjects()).containsExactly(ProjectId.of(projA));
        assertThat(readGate.openAnyRead(readerA).allowedProjects()).containsExactly(ProjectId.of(projA));

        // Wrong-project and nonexistent-project produce identical SESSION_NOT_GRANTED (no existence oracle)
        Expect.fails(() -> readGate.openProjectRead(readerA, projB), TrustCode.SESSION_NOT_GRANTED);
        Expect.fails(() -> readGate.openProjectRead(readerA, ghostProject), TrustCode.SESSION_NOT_GRANTED);

        // Ungranted, expired, and revoked callers are refused on openProjectRead and openAnyRead
        for (String denied : List.of(ungranted, expiredReader, revokedReader)) {
            Expect.fails(() -> readGate.openProjectRead(denied, projA), TrustCode.SESSION_NOT_GRANTED);
            Expect.fails(() -> readGate.openAnyRead(denied), TrustCode.SESSION_NOT_GRANTED);
        }

        // McpCatalogReadService enforces ReadGate across all project-scoped and any-read endpoints
        for (String denied : List.of(ungranted, expiredReader, revokedReader)) {
            Expect.fails(() -> catalogReads.issues(denied, new IssuesQuery(projA, null, null, null, null, null, 10, null)),
                    TrustCode.SESSION_NOT_GRANTED);
            Expect.fails(() -> catalogReads.specs(denied, new SpecsQuery(projA, null, null, null, null, null, 10, null)),
                    TrustCode.SESSION_NOT_GRANTED);
            Expect.fails(() -> catalogReads.tasks(denied, new TasksQuery(projA, null, null, null, 10, null)),
                    TrustCode.SESSION_NOT_GRANTED);
            Expect.fails(() -> catalogReads.criteria(denied, new CriteriaQuery(projA, null, null, 10, null)),
                    TrustCode.SESSION_NOT_GRANTED);
            Expect.fails(() -> catalogReads.tests(denied, new TestReadService.Query(projA, null, null, "catalog",
                    null, null, null, 10, null)), TrustCode.SESSION_NOT_GRANTED);
            Expect.fails(() -> catalogReads.rules(denied, projA, null, null, null, null, null, null),
                    TrustCode.SESSION_NOT_GRANTED);
            Expect.fails(() -> catalogReads.renderRulesMarkdown(denied, projA, "en"), TrustCode.SESSION_NOT_GRANTED);
            Expect.fails(() -> catalogReads.codes(denied, new CatalogService.CodesQuery(null, null, 10, null)),
                    TrustCode.SESSION_NOT_GRANTED);
        }

        // Wrong-project isolation on McpCatalogReadService, McpDetailReadService, and McpQueryReadService
        Expect.fails(() -> catalogReads.issues(readerA, new IssuesQuery(projB, null, null, null, null, null, 10, null)),
                TrustCode.SESSION_NOT_GRANTED);
        Expect.fails(() -> catalogReads.issues(readerA, new IssuesQuery(ghostProject, null, null, null, null, null, 10, null)),
                TrustCode.SESSION_NOT_GRANTED);
        Expect.fails(() -> detailReads.adrs(readerA, new AdrReadService.ListQuery(projB, null, null, 10, null)),
                TrustCode.SESSION_NOT_GRANTED);
        Expect.fails(() -> detailReads.get(ungranted, List.of(s.issueId(1)), false), TrustCode.SESSION_NOT_GRANTED);
        Expect.fails(() -> queryReads.search(readerA, new SearchService.SearchQuery(projB, null, List.of("test"),
                null, null, null, null, 10, null)), TrustCode.SESSION_NOT_GRANTED);
        Expect.fails(() -> queryReads.attention(readerA, new AttentionService.AttentionQuery(projB, null, 10, null), false),
                TrustCode.SESSION_NOT_GRANTED);
        Expect.fails(() -> queryReads.stats(readerA, new StatsService.StatsQuery(projB, null)),
                TrustCode.SESSION_NOT_GRANTED);
        Expect.fails(() -> queryReads.history(readerA, new HistoryService.HistoryQuery(null, null, null, null, null,
                projB, null, null, null, null, null, 10, null)), TrustCode.SESSION_NOT_GRANTED);
        Expect.fails(() -> queryReads.verifications(readerA, new VerificationReadService.Query(projB, null, null, null,
                null, null, null, 10, null)), TrustCode.SESSION_NOT_GRANTED);
    }
}
