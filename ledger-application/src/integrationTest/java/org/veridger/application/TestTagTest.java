// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.history.Change;
import org.veridger.application.read.TestReadService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ConsoleTestService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.application.write.WriteResult.TestTagResult;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.TestTagState;
import org.veridger.domain.value.AuthorId;
import org.veridger.testing.TestOwners;

/** The tags of a project: made, renamed, retired and brought back, and which of them a case and a scope selector can be given. */
@VeridgerKind("INT")
@LedgerServiceTest
class TestTagTest {

    private static final String MILESTONE = "15.1.0";

    private static BatchOpInput.TestTag op(Scenario s, String action, String code, @Nullable String name,
            @Nullable Long version) {
        return new BatchOpInput.TestTag(s.projectId(), action, code, name, version, Scenario.REASON);
    }

    private static TestTagResult run(Scenario s, String actor, BatchOpInput.TestTag op) {
        return (TestTagResult) s.bean(BatchService.class).batch(actor, Scenario.uuid(), List.of(op)).results().getFirst();
    }

    private static TestTagResult tag(Scenario s, String action, String code, @Nullable String name, @Nullable Long version) {
        return run(s, Scenario.AUTHOR, op(s, action, code, name, version));
    }

    private static TestCaseSaveResult newCase(Scenario s, List<String> tags) {
        return s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(),
                null, null, "UNIT", "a case", null, "a purpose", null, null, null, null, null, null, null, tags, null, null,
                List.of(MILESTONE), Scenario.REASON));
    }

    private static TestCaseSaveResult retag(Scenario s, TestCaseSaveResult saved, List<String> tags) {
        return s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(),
                saved.id(), saved.version(), null, null, null, null, null, null, null, null, null, null, null, tags, null, null, null, Scenario.REASON));
    }

    private static TestReadService.View tags(Scenario s, int maxRows, @Nullable String cursor) {
        return s.bean(TestReadService.class).read(new TestReadService.Query(s.projectId(), null, null, "tags", null, null, null,
                maxRows, cursor), Set.of());
    }

    /** The last change of the tags of the case in its history. */
    private static @Nullable Change tagChange(Scenario s, TestCaseSaveResult saved) {
        return s.history(HistoryEntity.TEST_CASE, saved.id()).stream()
                .map(row -> s.changes(Objects.requireNonNull(row.id())).entries().get("tags")).filter(Objects::nonNull)
                .reduce((_, last) -> last).orElse(null);
    }

    private static String task(Scenario s) {
        return s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("scoped work")), Scenario.REASON, MILESTONE)).id();
    }

    private static BatchOpInput.TestLink rule(Scenario s, String task, String code) {
        return new BatchOpInput.TestLink(s.projectId(), "task", task, "add", null, null, "INCLUDE", "TAG", code, null, null,
                Scenario.REASON);
    }

    private static ValidationException refusedTag(Scenario s, List<String> tags) {
        return (ValidationException) Expect.failure(() -> newCase(s, tags), ValidationCode.CODE_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10018")
    @Test
    @DisplayName("a tag is made, renamed, retired and brought back under its version, each change is one history row of the project, and the tags are listed by code in pages")
    void theLifeOfATag(Scenario s) {
        TestRuns.enable(s, MILESTONE);

        TestTagResult made = tag(s, "create", "SLOW", "느린 시험", null);
        assertThat(List.of(made.code(), made.name(), made.state(), made.version())).containsExactly("SLOW", "느린 시험", "ACTIVE", 0L);
        assertThat(tag(s, "rename", "SLOW", "slow", 0L).name()).isEqualTo("slow");
        TestTagResult retired = tag(s, "retire", "SLOW", null, 1L);
        assertThat(List.of(retired.state(), retired.version())).containsExactly("RETIRED", 2L);
        assertThat(tag(s, "restore", "SLOW", null, 2L).state()).isEqualTo("ACTIVE");
        tag(s, "create", "AUTH", "auth", null);

        List<HistoryEntry> history = s.history(HistoryEntity.TEST_TAG, s.projectId() + "|SLOW");
        assertThat(history).extracting(HistoryEntry::op).containsExactly(HistoryOp.CREATE, HistoryOp.EDIT, HistoryOp.EDIT,
                HistoryOp.EDIT);
        assertThat(history).extracting(HistoryEntry::projectId).containsOnly(s.projectId());
        assertThat(s.changes(Objects.requireNonNull(history.get(1).id())).entries())
                .containsOnlyKeys("name").containsValue(new Change("느린 시험", "slow"));
        assertThat(s.changes(retired.historyId()).entries())
                .containsOnlyKeys("state").containsValue(new Change("ACTIVE", "RETIRED"));

        TestReadService.View first = tags(s, 1, null);
        assertThat(first.tags()).containsExactly(new TestReadService.TagRow("AUTH", "auth", "ACTIVE", 0L));
        assertThat(first.truncated()).isTrue();
        TestReadService.View second = tags(s, 1, first.nextCursor());
        assertThat(second.tags()).containsExactly(new TestReadService.TagRow("SLOW", "slow", "ACTIVE", 3L));
        assertThat(second.truncated()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10019")
    @Test
    @DisplayName("the owner makes, renames, retires and brings back a tag at the console without a grant, a sent form is one change, and the history names the owner")
    void theOwnerKeepsTheTagsAtTheConsole(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        ConsoleTestService console = s.bean(ConsoleTestService.class);
        String key = Scenario.uuid();

        TestTagResult made = console.createTag(TestOwners.OWNER, s.projectId(), "SLOW", "slow", key);
        assertThat(console.createTag(TestOwners.OWNER, s.projectId(), "SLOW", "slow", key)).isEqualTo(made);
        console.renameTag(TestOwners.OWNER, s.projectId(), "SLOW", "느린 시험", 0L, Scenario.uuid());
        assertThat(console.changeTagState(TestOwners.OWNER, s.projectId(), "SLOW", TestTagState.RETIRED, 1L, Scenario.uuid())
                .state()).isEqualTo("RETIRED");
        Expect.fails(() -> console.changeTagState(TestOwners.OWNER, s.projectId(), "SLOW", TestTagState.ACTIVE, 1L,
                Scenario.uuid()), ConflictCode.VERSION_CONFLICT);
        console.changeTagState(TestOwners.OWNER, s.projectId(), "SLOW", TestTagState.ACTIVE, 2L, Scenario.uuid());

        assertThat(tags(s, 10, null).tags()).containsExactly(new TestReadService.TagRow("SLOW", "느린 시험", "ACTIVE", 3L));
        assertThat(s.history(HistoryEntity.TEST_TAG, s.projectId() + "|SLOW")).hasSize(4)
                .extracting(row -> row.authorId().value()).containsOnly(AuthorId.OWNER.value());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10020")
    @Test
    @DisplayName("a tag is refused with a code or a name that another tag of the project has, under another version, without a change, without test_sync and when the project has no tests")
    void refusedChanges(Scenario s) {
        Expect.fails(() -> tag(s, "create", "SLOW", "slow", null), TrustCode.SESSION_NOT_GRANTED);
        TestRuns.enable(s, MILESTONE);
        tag(s, "create", "SLOW", "slow", null);
        tag(s, "create", "AUTH", "auth", null);

        Expect.fails(() -> tag(s, "create", "SLOW", "another", null), ConflictCode.DUPLICATE_KEY);
        Expect.fails(() -> tag(s, "create", "OTHER", "slow", null), ConflictCode.DUPLICATE_KEY);
        Expect.fails(() -> tag(s, "rename", "AUTH", "slow", 0L), ConflictCode.DUPLICATE_KEY);
        Expect.fails(() -> tag(s, "rename", "AUTH", "login", 1L), ConflictCode.VERSION_CONFLICT);
        Expect.fails(() -> tag(s, "rename", "NONE", "login", 0L), LookupCode.NOT_FOUND);
        Expect.fails(() -> tag(s, "rename", "AUTH", "auth", 0L), TransitionCode.NOTHING_CHANGES);
        Expect.fails(() -> tag(s, "restore", "AUTH", null, 0L), TransitionCode.NOTHING_CHANGES);
        String other = s.actorWith("issue_update");
        Expect.fails(() -> run(s, other, op(s, "create", "MINE", "mine", null)), TrustCode.SESSION_NOT_GRANTED);

        record Bad(BatchOpInput.TestTag op, String path, ValidationReason reason) {
        }
        for (Bad bad : List.of(new Bad(op(s, "delete", "AUTH", null, 0L), "action", ValidationReason.UNKNOWN_VALUE),
                new Bad(op(s, "create", "auth", "a", null), "code", ValidationReason.TEST_CASE_KIND_FORMAT),
                new Bad(op(s, "create", "NEW", null, null), "name", ValidationReason.REQUIRED),
                new Bad(op(s, "create", "NEW", "new", 0L), "expected_version", ValidationReason.EXISTS_ONLY_FOR),
                new Bad(op(s, "retire", "AUTH", "new", 0L), "name", ValidationReason.EXISTS_ONLY_FOR),
                new Bad(op(s, "retire", "AUTH", null, null), "expected_version", ValidationReason.REQUIRED))) {
            var refused = Expect.failure(() -> run(s, Scenario.AUTHOR, bad.op()), ValidationCode.VALIDATION_FAILED);
            assertThat(Expect.firstIssue(refused).path()).as(bad.toString()).endsWith(bad.path());
            assertThat(Expect.firstIssue(refused).reason()).as(bad.toString()).isEqualTo(bad.reason());
        }
        assertThat(tags(s, 10, null).tags()).extracting(TestReadService.TagRow::version).containsExactly(0L, 0L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10021")
    @Test
    @DisplayName("a case is given only active tags of its project: the refusal names the codes that can be given, a retired tag stays on the cases that have it, and the history shows the names of that time")
    void theTagsOfACase(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        assertThat(Expect.message(refusedTag(s, List.of("SLOW")))).contains("SLOW");
        tag(s, "create", "SLOW", "slow", null);
        tag(s, "create", "AUTH", "로그인", null);
        ValidationException unknown = refusedTag(s, List.of("AUTH", "slow"));
        assertThat(unknown.details()).containsEntry("valid", List.of("AUTH", "SLOW"));

        TestCaseSaveResult saved = newCase(s, List.of("SLOW", "AUTH", "SLOW"));
        assertThat(TestRuns.tagsOf(s, saved.id())).containsExactly("AUTH", "SLOW");
        assertThat(tagChange(s, saved)).isEqualTo(new Change(null, "slow,로그인"));

        tag(s, "retire", "SLOW", null, 0L);
        tag(s, "rename", "AUTH", "sign-in", 0L);
        ValidationException retired = refusedTag(s, List.of("SLOW"));
        assertThat(retired.details()).containsEntry("valid", List.of("AUTH"));
        TestCaseSaveResult kept = retag(s, saved, List.of("SLOW"));
        assertThat(TestRuns.tagsOf(s, saved.id())).containsExactly("SLOW");
        assertThat(tagChange(s, kept)).isEqualTo(new Change("sign-in,slow", "slow"));
        TestCaseSaveResult cleared = retag(s, kept, List.of());
        assertThat(TestRuns.tagsOf(s, saved.id())).isEmpty();
        Expect.fails(() -> retag(s, cleared, List.of("SLOW")), ValidationCode.CODE_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10251")
    @Test
    @DisplayName("the history of a case tells one tag whose name holds a comma from two tags with the parts of that name")
    void aNameWithACommaIsOneTag(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        tag(s, "create", "A", "a", null);
        tag(s, "create", "B", "b", null);
        tag(s, "create", "BOTH", "a,b", null);
        tag(s, "create", "QUOTED", "the \"slow\" ones", null);

        TestCaseSaveResult two = newCase(s, List.of("A", "B"));
        TestCaseSaveResult one = retag(s, two, List.of("BOTH"));
        assertThat(tagChange(s, one)).isEqualTo(new Change("a,b", "\"a,b\""));
        TestCaseSaveResult quoted = retag(s, one, List.of("QUOTED"));
        assertThat(tagChange(s, quoted)).isEqualTo(new Change("\"a,b\"", "\"the \"\"slow\"\" ones\""));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10022")
    @Test
    @DisplayName("a refusal lists the first codes and how many there are when the project has many tags")
    void aLongListIsCut(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        IntStream.range(10, 70).forEach(i -> TestRuns.tag(s, "t" + i));

        ValidationException refused = refusedTag(s, List.of("NONE"));

        assertThat(refused.details().get("valid")).hasSize(50).startsWith("T10").endsWith("T59");
        assertThat(refused.details()).containsEntry("validCount", List.of("60"));
        assertThat(Expect.message(refused)).contains("T59, ... (60)").doesNotContain("T60");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10023")
    @Test
    @DisplayName("a scope rule names an active tag, and the rules that already name a tag go on selecting its cases after it is retired")
    void theTagOfAScopeRule(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        tag(s, "create", "SLOW", "slow", null);
        TestCaseSaveResult saved = newCase(s, List.of("SLOW"));
        String task = task(s);
        BatchService batch = s.bean(BatchService.class);
        var unknown = (ValidationException) Expect.failure(() -> batch.batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(rule(s, task, "slow"))), ValidationCode.CODE_INVALID);
        assertThat(unknown.details()).containsEntry("valid", List.of("SLOW"));

        batch.batch(Scenario.AUTHOR, Scenario.uuid(), List.of(rule(s, task, "SLOW")));
        tag(s, "retire", "SLOW", null, 0L);

        Expect.fails(() -> batch.batch(Scenario.AUTHOR, Scenario.uuid(), List.of(rule(s, task(s), "SLOW"))),
                ValidationCode.CODE_INVALID);
        TestReadService.View scope = s.bean(TestReadService.class).read(new TestReadService.Query(s.projectId(), null, MILESTONE,
                "links", task, null, null, null, null), Set.of());
        assertThat(scope.gaps()).extracting(TestReadService.GapRow::caseId).containsExactly(saved.id());
    }
}
