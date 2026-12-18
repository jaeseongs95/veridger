// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.veridger.application.admin.GrantScreens;
import org.veridger.application.admin.SessionAliasService;
import org.veridger.application.admin.SessionListSort;
import org.veridger.application.admin.SessionListStatus;
import org.veridger.application.read.DateRange;
import org.veridger.application.read.DateRange.Column;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.model.LedgerSession.Flag;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.HistoryEntity;

/**
 * Verifies boundary and branch behavior of {@link SessionAuthorInput}, {@link ListDateFilter},
 * {@link GrantsController} form/filter helpers, {@link SessionNames}, {@link Links}, and
 * {@link ConsoleDatabaseConfiguration}.
 */
class ConsoleFilterLinksAndSessionTest {

    @Test
    @DisplayName("Session author input resolves, splits, and extracts host and session parts across all boundary forms")
    void sessionAuthorInputCoversAllSplitResolveAndPartBranches() {
        List<String> knownHosts = List.of("codex", "claude", "gemini");

        assertThat(SessionAuthorInput.defaultHost(null)).isEqualTo(SessionAuthorInput.CUSTOM_HOST);
        assertThat(SessionAuthorInput.defaultHost(List.of())).isEqualTo(SessionAuthorInput.CUSTOM_HOST);
        assertThat(SessionAuthorInput.defaultHost(knownHosts)).isEqualTo("codex");

        // resolve: standard host, duplicate prefix strip, custom host, blank effective host with and without fallback, blank session
        assertThat(SessionAuthorInput.resolve("codex", null, "s1", null)).isEqualTo("codex:s1");
        assertThat(SessionAuthorInput.resolve("codex", null, "codex:s1", null)).isEqualTo("codex:s1");
        assertThat(SessionAuthorInput.resolve("custom", "agent", "s2", null)).isEqualTo("agent:s2");
        assertThat(SessionAuthorInput.resolve("custom", "agent", "agent:s2", null)).isEqualTo("agent:s2");
        assertThat(SessionAuthorInput.resolve("custom", "  ", "s3", "claude:fallback")).isEqualTo("claude:fallback");
        assertThat(SessionAuthorInput.resolve("", null, "s3", "  ")).isEqualTo("s3");
        assertThat(SessionAuthorInput.resolve("codex", null, "  ", "claude:existing")).isEqualTo("claude:existing");
        assertThat(SessionAuthorInput.resolve("codex", null, null, "   ")).isNull();
        assertThat(SessionAuthorInput.resolve(null, null, null, null)).isNull();

        // split: null/blank, no colon, leading colon, known host, unknown host, null/empty known hosts
        SessionAuthorInput.Split empty = SessionAuthorInput.split(null, knownHosts);
        assertThat(empty).isEqualTo(new SessionAuthorInput.Split("codex", "", ""));
        assertThat(empty.isCustom()).isFalse();

        assertThat(SessionAuthorInput.split("just-session", knownHosts))
                .isEqualTo(new SessionAuthorInput.Split("codex", "", "just-session"));
        assertThat(SessionAuthorInput.split(":leading", knownHosts))
                .isEqualTo(new SessionAuthorInput.Split("codex", "", ":leading"));
        assertThat(SessionAuthorInput.split("claude:abc", knownHosts))
                .isEqualTo(new SessionAuthorInput.Split("claude", "", "abc"));

        SessionAuthorInput.Split unknownHost = SessionAuthorInput.split("other:abc", knownHosts);
        assertThat(unknownHost).isEqualTo(new SessionAuthorInput.Split("custom", "other", "abc"));
        assertThat(unknownHost.isCustom()).isTrue();

        assertThat(SessionAuthorInput.split("codex:abc", null))
                .isEqualTo(new SessionAuthorInput.Split("custom", "codex", "abc"));
        assertThat(SessionAuthorInput.split("codex:abc", List.of()))
                .isEqualTo(new SessionAuthorInput.Split("custom", "codex", "abc"));

        // hostPart and sessionPart
        assertThat(SessionAuthorInput.hostPart(null)).isEmpty();
        assertThat(SessionAuthorInput.hostPart("no-colon")).isEmpty();
        assertThat(SessionAuthorInput.hostPart(":leading")).isEmpty();
        assertThat(SessionAuthorInput.hostPart("codex:s1:extra")).isEqualTo("codex");

        assertThat(SessionAuthorInput.sessionPart(null)).isEmpty();
        assertThat(SessionAuthorInput.sessionPart("no-colon")).isEqualTo("no-colon");
        assertThat(SessionAuthorInput.sessionPart(":leading")).isEqualTo(":leading");
        assertThat(SessionAuthorInput.sessionPart("codex:s1:extra")).isEqualTo("s1:extra");
    }

    @Test
    @DisplayName("List date filter translates ranges, time zones, sort columns, validation errors, and sort links")
    void listDateFilterQueryValidationAndModelPopulation() {
        LocalDate may1 = LocalDate.of(2026, 5, 1);
        LocalDate may3 = LocalDate.of(2026, 5, 3);

        // No range, no sort
        ListDateFilter empty = new ListDateFilter(null, null, null, null, null, null);
        assertThat(empty.hasRange()).isFalse();
        assertThat(empty.query(false)).isEqualTo(DateRange.NONE);

        // Only dateFrom with Asia/Seoul timezone and default dateField -> CREATED / OCCURRED
        ListDateFilter fromOnly = new ListDateFilter(null, may1, null, "Asia/Seoul", "created", "asc");
        assertThat(fromOnly.hasRange()).isTrue();
        DateRange fromQuery = fromOnly.query(false);
        assertThat(fromQuery.field()).isEqualTo(Column.CREATED);
        assertThat(fromQuery.from()).isEqualTo(Instant.parse("2026-04-30T15:00:00Z"));
        assertThat(fromQuery.until()).isNull();
        assertThat(fromQuery.sort()).isEqualTo(Column.CREATED);
        assertThat(fromQuery.ascending()).isTrue();

        DateRange historyFromQuery = fromOnly.query(true);
        assertThat(historyFromQuery.field()).isEqualTo(Column.OCCURRED);
        assertThat(historyFromQuery.sort()).isEqualTo(Column.OCCURRED);
        assertThat(historyFromQuery.ascending()).isTrue();

        // Only dateTo with null timezone (defaults to UTC), updated dateField, and desc sort
        ListDateFilter toOnly = new ListDateFilter("updated", null, may3, null, "updated", "desc");
        assertThat(toOnly.hasRange()).isTrue();
        DateRange toQuery = toOnly.query(false);
        assertThat(toQuery.field()).isEqualTo(Column.UPDATED);
        assertThat(toQuery.from()).isNull();
        assertThat(toQuery.until()).isEqualTo(Instant.parse("2026-05-04T00:00:00Z"));
        assertThat(toQuery.sort()).isEqualTo(Column.UPDATED);
        assertThat(toQuery.ascending()).isFalse();

        // Same day range with direction=asc but null sort -> ascending remains false
        ListDateFilter sameDay = new ListDateFilter("created", may1, may1, "UTC", null, "asc");
        DateRange sameDayQuery = sameDay.query(false);
        assertThat(sameDayQuery.from()).isEqualTo(Instant.parse("2026-05-01T00:00:00Z"));
        assertThat(sameDayQuery.until()).isEqualTo(Instant.parse("2026-05-02T00:00:00Z"));
        assertThat(sameDayQuery.sort()).isNull();
        assertThat(sameDayQuery.ascending()).isFalse();

        // Validation failures: inverted range, invalid direction, invalid timezone, updated on history, unknown field
        assertThatThrownBy(() -> new ListDateFilter(null, may3, may1, null, null, null).query(false))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues().getFirst().reason())
                        .isEqualTo(ValidationReason.OUT_OF_RANGE));
        assertThatThrownBy(() -> new ListDateFilter(null, null, null, null, "created", "sideways").query(false))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues().getFirst().reason())
                        .isEqualTo(ValidationReason.UNKNOWN_VALUE));
        assertThatThrownBy(() -> new ListDateFilter(null, may1, null, "Mars/Olympus", null, null).query(false))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues().getFirst().reason())
                        .isEqualTo(ValidationReason.MUST_MATCH));
        assertThatThrownBy(() -> new ListDateFilter("updated", may1, null, null, null, null).query(true))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues().getFirst().allowed())
                        .containsExactly("created"));
        assertThatThrownBy(() -> new ListDateFilter("unknown", may1, null, null, null, null).query(false))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues().getFirst().allowed())
                        .containsExactly("created", "updated"));
        assertThatThrownBy(() -> new ListDateFilter(null, null, null, null, "updated", null).query(true))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues().getFirst().path())
                        .isEqualTo("sort"));

        // populate() on /issues with default sort (sort == null)
        Map<String, Object> defaultModel = new LinkedHashMap<>();
        Map<String, String> defaultFilters = new LinkedHashMap<>();
        empty.populate(defaultModel, "/issues", defaultFilters, 25, ListDateColumn.UPDATED);
        ListDateFilter.SortLink createdInactive = (ListDateFilter.SortLink) defaultModel.get("createdSort");
        ListDateFilter.SortLink updatedDefault = (ListDateFilter.SortLink) defaultModel.get("updatedSort");
        assertThat(createdInactive.ariaSort()).isNull();
        assertThat(createdInactive.arrow()).isEqualTo("↕");
        assertThat(createdInactive.href()).contains("sort=created", "direction=desc");
        assertThat(updatedDefault.ariaSort()).isEqualTo("descending");
        assertThat(updatedDefault.arrow()).isEqualTo("↓");
        assertThat(updatedDefault.href()).contains("sort=updated", "direction=asc");

        // populate() on /issues with explicit ascending sort and date bounds
        Map<String, Object> ascModel = new LinkedHashMap<>();
        Map<String, String> ascFilters = new LinkedHashMap<>();
        new ListDateFilter("created", may1, may3, "UTC", "created", "asc")
                .populate(ascModel, "/issues", ascFilters, 25, ListDateColumn.UPDATED);
        ListDateFilter.SortLink createdAsc = (ListDateFilter.SortLink) ascModel.get("createdSort");
        assertThat(createdAsc.ariaSort()).isEqualTo("ascending");
        assertThat(createdAsc.arrow()).isEqualTo("↑");
        assertThat(createdAsc.href()).contains("sort=created", "direction=desc", "dateFrom=2026-05-01", "dateTo=2026-05-03");

        // populate() on /history omits updatedSort
        Map<String, Object> historyModel = new LinkedHashMap<>();
        new ListDateFilter("created", may1, null, "UTC", "created", "desc")
                .populate(historyModel, "/history", new LinkedHashMap<>(), 25, ListDateColumn.CREATED);
        assertThat(historyModel).containsKey("createdSort").doesNotContainKey("updatedSort");
        ListDateFilter.SortLink historyDesc = (ListDateFilter.SortLink) historyModel.get("createdSort");
        assertThat(historyDesc.ariaSort()).isEqualTo("descending");
        assertThat(historyDesc.arrow()).isEqualTo("↓");
        assertThat(historyDesc.href()).contains("direction=asc");

        // unknown sort token falls back cleanly without matching either column
        Map<String, Object> unknownSortModel = new LinkedHashMap<>();
        new ListDateFilter(null, null, null, null, "bogus", null)
                .populate(unknownSortModel, "/issues", new LinkedHashMap<>(), 25, ListDateColumn.CREATED);
        assertThat(((ListDateFilter.SortLink) unknownSortModel.get("createdSort")).ariaSort()).isNull();
        assertThat(((ListDateFilter.SortLink) unknownSortModel.get("updatedSort")).ariaSort()).isNull();

        assertThat(ListDateColumn.fromWireValue(null)).isEmpty();
        assertThat(ListDateColumn.fromWireValue("other")).isEmpty();
        assertThat(ListDateColumn.CREATED.toDateRangeColumn(true)).contains(DateRange.Column.OCCURRED);
        assertThat(ListDateColumn.UPDATED.toDateRangeColumn(true)).isEmpty();
        assertThat(SortDirection.fromWireValue(null)).isEmpty();
        assertThat(SortDirection.fromWireValue("sideways")).isEmpty();
        assertThat(SortDirection.wireValues()).containsExactly("asc", "desc");
        assertThat(org.veridger.admin.update.UpdateStatus.State.parse(null))
                .isEqualTo(org.veridger.admin.update.UpdateStatus.State.IDLE);
        assertThat(org.veridger.admin.update.UpdateStatus.State.parse("BOGUS"))
                .isEqualTo(org.veridger.admin.update.UpdateStatus.State.IDLE);
        for (org.veridger.admin.update.UpdateStatus.State state : org.veridger.admin.update.UpdateStatus.State.values()) {
            assertThat(org.veridger.admin.update.UpdateStatus.State.parse(state.name())).isEqualTo(state);
        }
    }

    @Test
    @DisplayName("Grants controller form split and filter helpers handle blank values, custom hosts, and comma-separated scopes")
    void grantsControllerFormAndFilterEdgeBranches() {
        List<String> knownHosts = List.of("codex", "claude");

        // AuthorGrantForm.split: non-null customHost with host+session, blank sessionId, blank author, null host with sessionId & null customHost
        GrantsController.AuthorGrantForm withCustomHost = new GrantsController.AuthorGrantForm(
                null, "custom", "myhost", "s1", "p1", List.of("issue"), null, null, null, null);
        assertThat(withCustomHost.split(knownHosts)).isEqualTo(new SessionAuthorInput.Split("custom", "myhost", "s1"));

        GrantsController.AuthorGrantForm nullHostNullCustom = new GrantsController.AuthorGrantForm(
                null, null, null, "s2", "p1", List.of("issue"), null, null, null, null);
        assertThat(nullHostNullCustom.split(knownHosts)).isEqualTo(new SessionAuthorInput.Split("codex", "", "s2"));

        GrantsController.AuthorGrantForm blankFields = new GrantsController.AuthorGrantForm(
                "   ", "codex", null, "   ", "p1", List.of(), null, null, null, null);
        assertThat(blankFields.split(knownHosts)).isEqualTo(new SessionAuthorInput.Split("codex", "", ""));

        // GrantsFilter: NONE, comma-separated scopes with blank tokens and duplicates, narrowing, parameters
        assertThat(GrantsFilter.NONE.scopeTokens()).isEmpty();
        GrantsFilter filter = new GrantsFilter("term", "codex", "demo", List.of("issue, , task", " task , spec "),
                "Expiring", "recent", 20, "cur-1", null, "claude:s1");
        assertThat(filter.scopeTokens()).containsExactly("issue", "task", "spec");
        GrantScreens.Narrowing narrowing = filter.narrowing();
        assertThat(narrowing.q()).isEqualTo("term");
        assertThat(narrowing.host()).isEqualTo("codex");
        assertThat(narrowing.project()).isEqualTo("demo");
        assertThat(narrowing.scopes()).containsExactly("issue", "task", "spec");
        assertThat(narrowing.status()).isEqualTo(SessionListStatus.EXPIRING);
        assertThat(narrowing.sort()).isEqualTo(SessionListSort.RECENT);
        assertThat(narrowing.limit()).isEqualTo(20);
        assertThat(narrowing.cursor()).isEqualTo("cur-1");
        assertThat(narrowing.session()).isEqualTo("claude:s1");
        assertThat(filter.narrowingCount()).as("text, host, project, permissions and status").isEqualTo(5);
        assertThat(filter.parameters()).containsEntry("q", "term").containsEntry("host", "codex")
                .containsEntry("project", "demo").containsEntry("scope", "issue,task,spec")
                .containsEntry("status", "expiring").containsEntry("sort", "recent").containsEntry("session", "claude:s1");
        GrantsFilter unknown = new GrantsFilter(" ", "", null, null, "soon", "size", null, " ", null, " ");
        assertThat(unknown.statusValue()).as("an unknown status is any").isEqualTo(SessionListStatus.ANY);
        assertThat(unknown.sortValue()).as("an unknown order is the alias order").isEqualTo(SessionListSort.ALIAS);
        GrantScreens.Narrowing blank = unknown.narrowing();
        assertThat(blank.q()).isNull();
        assertThat(blank.host()).isNull();
        assertThat(blank.cursor()).isNull();
        assertThat(blank.session()).as("a blank selection selects nothing").isNull();
        assertThat(blank.limit()).isEqualTo(Paging.DEFAULT_LIMIT);
        assertThat(unknown.narrowingCount()).isZero();
        assertThat(unknown.parameters().values()).allMatch(value -> value == null || value.isBlank());
    }

    @Test
    @DisplayName("Session names resolve aliases by generation time, history offset, lazy service load, and deletion filter")
    void sessionNamesCoversLazyLoadingTimeHistoryAndVisibility() {
        Instant t1 = Instant.parse("2026-11-01T00:00:00Z");
        Instant t2 = Instant.parse("2026-11-10T00:00:00Z");
        Instant beforeT1 = Instant.parse("2026-10-15T00:00:00Z");

        LedgerSession activeGen1 = new LedgerSession("claude:s1", 1L, "Alpha One", Flag.YES, Flag.NO, 0L, t1);
        LedgerSession activeGen2 = new LedgerSession("claude:s1", 2L, "Alpha Two", Flag.YES, Flag.NO, 100L, t2);
        LedgerSession nullOpened = new LedgerSession("codex:s2", 1L, "Legacy Box", Flag.YES, Flag.NO, 0L, null);
        LedgerSession deleted = new LedgerSession("gemini:s3", 1L, "Removed", Flag.NO, Flag.YES, 0L, t1);
        LedgerSession ownerRow = new LedgerSession("user:owner", 1L, "Owner", Flag.YES, Flag.NO, 0L, t1);

        AtomicInteger serviceLoads = new AtomicInteger();
        SessionAliasService stubService = new SessionAliasService(null, null, null) {
            @Override
            public List<LedgerSession> sessions() {
                serviceLoads.incrementAndGet();
                return List.of(activeGen1, activeGen2, nullOpened, deleted, ownerRow);
            }
        };

        // use(null) keeps lazy loading active and caches the single service call
        SessionNames names = new SessionNames(stubService);
        names.use(null);
        assertThat(names.alias("claude:s1")).isEqualTo("Alpha Two");
        assertThat(names.alias("claude:unknown")).isNull();
        assertThat(names.alias("user:owner")).isNull();
        assertThat(names.label("claude:s1")).isEqualTo("Alpha Two");
        assertThat(names.label("claude:unknown")).isEqualTo("claude:unknown");
        assertThat(names.label("user:owner")).isEqualTo("user:owner");
        assertThat(serviceLoads.get()).isEqualTo(1);

        // label(author, Instant): null instant, exact/between generations, before first generation, null openedAt
        assertThat(names.label("claude:s1", null)).isEqualTo("Alpha Two");
        assertThat(names.label("claude:s1", t1)).isEqualTo("Alpha One");
        assertThat(names.label("claude:s1", t2)).isEqualTo("Alpha Two");
        assertThat(names.label("claude:s1", beforeT1)).isEqualTo("claude:s1");
        assertThat(names.label("codex:s2", beforeT1)).isEqualTo("Legacy Box");

        // labelHistory(author, historyId): matches historyId > historyAfterId
        assertThat(names.labelHistory("claude:s1", 0L)).isEqualTo("claude:s1");
        assertThat(names.labelHistory("claude:s1", 50L)).isEqualTo("Alpha One");
        assertThat(names.labelHistory("claude:s1", 101L)).isEqualTo("Alpha Two");

        // visibleAuthors excludes deleted sessions and non-session ids
        assertThat(names.visibleAuthors()).containsExactlyInAnyOrder("claude:s1", "codex:s2");
    }

    @Test
    @DisplayName("Links formats HTTP checks, item pages, history item hrefs, attention drilldowns, and filtered links")
    void linksCoversAllEntityAttentionAndFilterBranches() {
        Links links = new Links();

        assertThat(links.isHttp(null)).isFalse();
        assertThat(links.isHttp("http://example.test/a")).isTrue();
        assertThat(links.isHttp("HTTPS://EXAMPLE.TEST/b")).isTrue();
        assertThat(links.isHttp("ftp://example.test/c")).isFalse();
        assertThat(links.isHttp("javascript:alert(1)")).isFalse();

        assertThat(links.hasItemPage("issue")).isTrue();
        assertThat(links.hasItemPage("spec")).isTrue();
        assertThat(links.hasItemPage("task")).isTrue();
        assertThat(links.hasItemPage("criterion")).isTrue();
        assertThat(links.hasItemPage("deliverable")).isFalse();
        assertThat(links.hasItemPage("unknown")).isFalse();
        assertThat(links.hasItemPage(null)).isFalse();

        for (HistoryEntity entity : List.of(HistoryEntity.DELIVERABLE, HistoryEntity.ISSUE_TASK,
                HistoryEntity.ISSUE_SPEC, HistoryEntity.SPEC_TASK, HistoryEntity.ISSUE_RELATION,
                HistoryEntity.CRITERION_LINK, HistoryEntity.ISSUE_CASE)) {
            assertThatThrownBy(() -> links.itemPage(entity.token())).isInstanceOf(IllegalArgumentException.class);
        }

        // historyItemHref across all entity kinds including test_plan (unlinked), test_case, test_run, adr, and deliverable owners
        assertThat(links.historyItemHref("issue", "P-I-0001")).isEqualTo("/issues/P-I-0001");
        assertThat(links.historyItemHref("issue_case", "P-I-0001|C1")).isEqualTo("/issues/P-I-0001");
        assertThat(links.historyItemHref("issue_task", "P-I-0001|P-T-0001")).isEqualTo("/issues/P-I-0001");
        assertThat(links.historyItemHref("issue_spec", "P-I-0001|P-S-0001")).isEqualTo("/issues/P-I-0001");
        assertThat(links.historyItemHref("issue_relation", "P-I-0001|P-I-0002")).isEqualTo("/issues/P-I-0001");
        assertThat(links.historyItemHref("spec", "P-S-0001")).isEqualTo("/specs/detail?id=P-S-0001");
        assertThat(links.historyItemHref("spec_task", "P-S-0001|P-T-0001")).isEqualTo("/specs/detail?id=P-S-0001");
        assertThat(links.historyItemHref("task", "P-T-0001")).isEqualTo("/tasks/detail?id=P-T-0001");
        assertThat(links.historyItemHref("criterion", "P-RC-0001")).isEqualTo("/criteria/detail?id=P-RC-0001");
        assertThat(links.historyItemHref("criterion_link", "P-RC-0001|P-T-0001")).isEqualTo("/criteria/detail?id=P-RC-0001");
        assertThat(links.historyItemHref("adr", "P-ADR-0001")).isEqualTo("/adrs/P-ADR-0001");
        assertThat(links.historyItemHref("test_case", "P-TC-UNIT-0001")).isEqualTo("/tests/P-TC-UNIT-0001");
        assertThat(links.historyItemHref("test_case", "proj-1")).isEqualTo("/tests?project=proj-1");
        assertThat(links.historyItemHref("test_run", "P-TR-0001")).isEqualTo("/tests/runs/P-TR-0001");
        assertThat(links.historyItemHref("test_plan", "P-TP-0001")).isNull();
        assertThat(links.historyItemHref("deliverable", "issue:P-I-0001@pr:42")).isEqualTo("/issues/P-I-0001");
        assertThat(links.historyItemHref("deliverable", "task:P-T-0001@commit:abc")).isEqualTo("/tasks/detail?id=P-T-0001");
        assertThat(links.historyItemHref("deliverable", "unknown:X@pr:1")).isNull();

        // attentionHref across all AttentionKind enum constants with and without project
        assertThat(links.attentionHref("demo", AttentionKind.OPEN_WITH_DELIVERABLE))
                .isEqualTo("/issues?project=demo&attention=OPEN_WITH_DELIVERABLE");
        assertThat(links.attentionHref(null, AttentionKind.RESOLVED_WITHOUT_DELIVERABLE))
                .isEqualTo("/issues?attention=RESOLVED_WITHOUT_DELIVERABLE");
        assertThat(links.attentionHref("", AttentionKind.OPEN_NO_OWNER))
                .isEqualTo("/issues?attention=OPEN_NO_OWNER");
        assertThat(links.attentionHref("demo", AttentionKind.SPEC_COMPLETED_NOT_VERIFIED))
                .isEqualTo("/specs?project=demo&attention=SPEC_COMPLETED_NOT_VERIFIED");
        assertThat(links.attentionHref("demo", AttentionKind.TASK_UNKNOWN))
                .isEqualTo("/tasks?project=demo&attention=TASK_UNKNOWN");
        assertThat(links.attentionHref(null, AttentionKind.DONE_NOT_VERIFIED))
                .isEqualTo("/tasks?attention=DONE_NOT_VERIFIED");

        // statHref and projectHref with blank/null params
        assertThat(links.statHref("demo", "/issues", "status", "OPEN")).isEqualTo("/issues?project=demo&status=OPEN");
        assertThat(links.statHref(null, "/issues", "status", "")).isEqualTo("/issues");
        assertThat(links.statHref("demo", "/issues", null, "OPEN")).isEqualTo("/issues?project=demo");
        assertThat(links.projectHref("/tasks", "demo")).isEqualTo("/tasks?project=demo");
        assertThat(links.projectHref("/tasks", "  ")).isEqualTo("/tasks");
    }

    @Test
    @DisplayName("Console database configuration can be instantiated and fails context startup without a registered driver")
    void consoleDatabaseConfigurationFailsStartupWithoutRegisteredDriver() {
        assertThat(new ConsoleDatabaseConfiguration()).isNotNull();
        new ApplicationContextRunner()
                .withUserConfiguration(ConsoleDatabaseConfiguration.class)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).isNotNull();
                });
    }
}
