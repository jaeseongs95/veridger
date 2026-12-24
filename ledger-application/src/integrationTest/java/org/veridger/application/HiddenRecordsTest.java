// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.workrule.WorkRuleDraftService;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRulePublishService;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.AdrSaveCommand.LinkInput;
import org.veridger.application.write.AdrService;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.CorrectCommand;
import org.veridger.application.write.CorrectService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.RecordCaseService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.application.write.RecordVerificationCommand.ItemInput;
import org.veridger.application.write.RecordVerificationCommand.TargetInput;
import org.veridger.application.write.RecordVerificationService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.RuleDecideCommand;
import org.veridger.application.write.RuleProposeCommand;
import org.veridger.application.write.RulesAckCommand;
import org.veridger.application.write.RulesPublishCommand;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WorkRuleWriteService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.application.write.WriteResult.TestWaiverResult;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.testing.TestOwners;

/**
 * A write that names a record by its id answers a session without any live permission on the project of the record as it
 * answers an id that no record has. One permission on the project is enough to be told which permission is missing.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class HiddenRecordsTest {

    private static final String MILESTONE = "r";
    private static final String[] ALL = Scope.assignable().stream().map(Scope::token).toArray(String[]::new);
    private static final List<ItemInput> ITEMS = List.of(new ItemInput("text", "read", "fine", "fine", "PASS"));

    /** The project of the scenario with records in it, and {@code own}, a project in which {@code outsider} may do everything. */
    private record World(Scenario s, String own, String outsider) {

        static World of(Scenario s) {
            String own = s.otherProject();
            TestRuns.enable(s, MILESTONE);
            TestRuns.attributeOf(s, own, "test_cases", "Y");
            TestRuns.attribute(s, "test_gate", "N");
            String outsider = s.actorWithoutGrants();
            for (String project : List.of(s.projectId(), own)) {
                s.grant(Scenario.AUTHOR, project, ALL);
            }
            s.grant(outsider, own, ALL);
            return new World(s, own, outsider);
        }

        String ownIssue() {
            return saved("issue", Scenario.issueFieldsIn(own, "Mine"));
        }

        String ownTask() {
            return saved("task", Scenario.taskFieldsIn(own, "Mine"));
        }

        String ownSpec() {
            Map<String, String> fields = s.specFields("Mine");
            fields.put("project_id", own);
            return saved("spec", fields);
        }

        String ownCase() {
            return caseIn(own);
        }

        String caseIn(String project) {
            return s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, caseOf(project, null)).id();
        }

        String decisionIn(String project) {
            return s.bean(AdrService.class).save(Scenario.AUTHOR, decision(null, project, List.of(), List.of())).id();
        }

        private String saved(String entity, Map<String, String> fields) {
            return s.bean(SaveService.class).save(Scenario.AUTHOR, s.create(entity, null, fields)).id();
        }
    }

    /** One write that names a record of the project of the scenario: {@code hidden} is its id and {@code write} the write for an id. */
    private record Attempt(String hidden, Function<String, BatchOpInput> write, ErrorCode refusal) {
    }

    /** One kind of write, by name; {@code prepare} makes the record and says how it is written to. */
    record Named<T>(String name, Function<World, T> prepare) {
        @Override
        public String toString() {
            return name;
        }
    }

    private static Named<Attempt> of(String name, Function<World, String> hidden,
            Function<World, Function<String, BatchOpInput>> write) {
        return new Named<>(name, w -> new Attempt(hidden.apply(w), write.apply(w), LookupCode.NOT_FOUND));
    }

    /** A write that is wrong whatever record it names, so it is refused before any record is looked up. */
    private static Named<Attempt> malformed(String name, Function<World, String> hidden, Function<String, BatchOpInput> write) {
        return new Named<>(name, w -> new Attempt(hidden.apply(w), write, ValidationCode.VALIDATION_FAILED));
    }

    static List<Named<Attempt>> operations() {
        Function<World, String> issue = w -> w.s().newIssue("hidden").id();
        Function<World, String> spec = w -> w.s().newSpec("hidden").id();
        Function<World, String> task = w -> w.s().newTask("hidden").id();
        Function<World, String> criterion = w -> w.s().newCriterion("H", MILESTONE, "hidden").id();
        Function<World, String> kase = w -> w.caseIn(w.s().projectId());
        return List.of(
                of("edit an issue", issue, w -> id -> edit(w, "issue", id, Map.of("title", "after"))),
                of("edit a specification", spec, w -> id -> edit(w, "spec", id, Map.of("title", "after"))),
                of("edit a task", task, w -> id -> edit(w, "task", id, Map.of("title", "after"))),
                of("edit a criterion", criterion, w -> id -> edit(w, "criterion", id, Map.of("criterion_text", "after"))),
                of("take a task into an own project", task, w -> id -> edit(w, "task", id, Map.of("project_id", w.own()))),
                of("name the parent of a specification", spec, w -> {
                    String own = w.ownSpec();
                    return id -> edit(w, "spec", own, Map.of("parent_id", id));
                }),
                of("dispute an issue", issue, _ -> id -> move("issue", id, "DISPUTED", null)),
                of("start a specification", spec, _ -> id -> move("spec", id, "ACTIVE", null)),
                of("start a task", task, _ -> id -> move("task", id, "ACTIVE", null)),
                of("start a criterion", criterion, _ -> id -> move("criterion", id, "ACTIVE", null)),
                of("verify an issue as its author", w -> w.s().resolvedIssue("hidden").id(),
                        _ -> id -> move("issue", id, "VERIFIED", null)),
                of("move a verified issue as its author", w -> w.s().verifiedIssue("hidden").id(),
                        _ -> id -> move("issue", id, "OPEN", null)),
                malformed("move an issue to a state that is none", issue, id -> move("issue", id, "SOMEWHERE", null)),
                of("merge an own issue into another", issue, w -> {
                    String own = w.ownIssue();
                    return id -> move("issue", own, "MERGED", id);
                }),
                of("hand in a deliverable of an issue", issue, _ -> id -> deliverable("issue", id, "code_change")),
                of("hand in a deliverable of a specification", spec, _ -> id -> deliverable("spec", id, "code_change")),
                of("hand in a deliverable of a task", task, _ -> id -> deliverable("task", id, "code_change")),
                malformed("hand in a deliverable without a kind", task, id -> deliverable("task", id, "")),
                of("record an observation", issue,
                        _ -> id -> new BatchOpInput.RecordCase(id, "seen", Scenario.REASON, null, null, null, null)),
                of("link from an issue to an own task", issue, w -> {
                    String own = w.ownTask();
                    return id -> link("issue_task", id, own);
                }),
                of("link from an own issue to a task", task, w -> {
                    String own = w.ownIssue();
                    return id -> link("issue_task", own, id);
                }),
                malformed("link from an issue to a task that is none", issue, id -> link("issue_task", id, "no task at all?")),
                of("link from an own issue to a specification", spec, w -> {
                    String own = w.ownIssue();
                    return id -> link("issue_spec", own, id);
                }),
                of("link from an own specification to a task", task, w -> {
                    String own = w.ownSpec();
                    return id -> link("spec_task", own, id);
                }),
                of("relate an own issue to another", issue, w -> {
                    String own = w.ownIssue();
                    return id -> link("same_site", own, id);
                }),
                of("link from a criterion to an own task", criterion, w -> {
                    String own = w.ownTask();
                    return id -> link("criterion_task", id, own);
                }),
                of("link from a criterion to an own issue", criterion, w -> {
                    String own = w.ownIssue();
                    return id -> link("criterion_issue", id, own);
                }),
                of("link from a criterion to an own specification", criterion, w -> {
                    String own = w.ownSpec();
                    return id -> link("criterion_spec", id, own);
                }),
                of("link from an issue to a rule", issue, w -> id -> link("issue_rule", id, w.s().code() + "-R-0001")),
                of("link from a test case to a milestone", kase,
                        _ -> id -> link("test_case_milestone", id, UUID.randomUUID().toString())),
                of("link from an own test case to a specification", spec, w -> {
                    String own = w.ownCase();
                    return id -> link("test_case_spec", own, id);
                }),
                of("correct an entry of an issue", w -> Long.toString(w.s().newIssue("hidden").historyId()),
                        _ -> HiddenRecordsTest::correction),
                of("correct an entry of a verification", w -> {
                    String id = w.s().verifiedIssue("hidden").id();
                    return Long.toString(Objects.requireNonNull(w.s().history(HistoryEntity.ISSUE, id).stream()
                            .filter(row -> row.op() == HistoryOp.TRANSITION).toList().getLast().id()));
                }, _ -> HiddenRecordsTest::correction),
                of("correct an entry that no correction is for", w -> Long.toString(w.s().bean(TestSyncService.class)
                        .saveCase(Scenario.AUTHOR, caseOf(w.s().projectId(), null)).historyId()), _ -> HiddenRecordsTest::correction),
                of("correct an entry of a link that ends in another project", w -> {
                    String hidden = w.s().newTask("hidden").id();
                    return Long.toString(w.s().bean(LinkService.class).link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(),
                            "issue_task", w.ownIssue(), hidden, Scenario.REASON, null)).historyId());
                }, _ -> HiddenRecordsTest::correction),
                of("record a verification of an issue", issue, w -> id -> verification(w.own(), "issue", id)),
                of("record a verification of a specification", spec, w -> id -> verification(w.own(), "spec", id)),
                of("record a verification of a task", task, w -> id -> verification(w.own(), "task", id)),
                of("choose the tests of a task", task, w -> id -> new BatchOpInput.TestScope(w.own(), "task", id, "add",
                        null, MILESTONE, null, "CASE", "X-TC-UNIT-0001", null, Scenario.REASON)),
                of("take back a waiver", HiddenRecordsTest::waiver, w -> id -> new BatchOpInput.TestWaiver(w.own(), "withdraw",
                        null, null, null, null, id, 0L, Scenario.REASON)),
                of("edit a test case", kase, w -> id -> batched(caseOf(w.own(), id))),
                of("make a test case for a specification", spec, w -> id -> new BatchOpInput.TestCaseSave(w.own(), null, null,
                        "UNIT", "Total", "Checks the total", null, null, null, null, null, null, null, null, null, null, null,
                        List.of(id), Scenario.REASON)),
                of("put an issue into an own milestone", issue, w -> id -> new BatchOpInput.Milestone(w.own(), "Mine",
                        Scenario.REASON, true, null, new BatchOpInput.MilestoneItems(List.of(id), null, null), null)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9626")
    @ParameterizedTest
    @MethodSource("operations")
    @DisplayName("a batch operation on a record of a project without any permission answers as one on a record that is not there")
    void inABatch(Named<Attempt> operation, Scenario s) {
        World w = World.of(s);
        Attempt attempt = operation.prepare().apply(w);
        BatchOpInput first = new BatchOpInput.Save("issue", Fields.of(Scenario.issueFieldsIn(w.own(), "First")),
                Scenario.REASON, null, null);
        Function<String, Object> call = id -> s.bean(BatchService.class).batch(w.outsider(), Scenario.uuid(),
                List.of(first, attempt.write().apply(id)));

        LedgerException hidden = refused(call, attempt.hidden());

        assertThat(hidden.code()).isEqualTo(attempt.refusal());
        assertThat(hidden.details()).containsEntry("op_index", List.of("2"));
        String absent = absent(attempt.hidden());
        assertThat(text(hidden, attempt.hidden())).isEqualTo(text(refused(call, absent), absent));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9627")
    @ParameterizedTest
    @MethodSource("operations")
    @DisplayName("a single write to a record of a project without any permission answers as one to a record that is not there")
    void alone(Named<Attempt> operation, Scenario s) {
        World w = World.of(s);
        Attempt attempt = operation.prepare().apply(w);
        assertSameAnswer(attempt.hidden(), id -> single(s, w.outsider(), attempt.write().apply(id)));
    }

    /** The writes that no batch takes. */
    static List<Named<Alone>> singles() {
        return List.of(
                new Named<>("verify an issue", w -> new Alone(w.s().resolvedIssue("hidden").id(), id -> w.s()
                        .bean(ReviewService.class).review(w.outsider(), w.s().move("issue", id, 2, "VERIFIED", null)))),
                new Named<>("correct an entry of a review", w -> new Alone(Long.toString(w.s().newIssue("hidden").historyId()),
                        id -> w.s().bean(ReviewService.class).reviewCorrect(w.outsider(),
                                new CorrectCommand(Scenario.uuid(), Long.valueOf(id), Scenario.REASON)))),
                new Named<>("decide on a waiver", w -> new Alone(waiver(w), id -> w.s().bean(ReviewService.class)
                        .review(w.outsider(), w.s().move("test_waiver", id, 0, "APPROVED", null)))),
                new Named<>("edit a decision record", w -> new Alone(w.decisionIn(w.s().projectId()), id -> w.s()
                        .bean(AdrService.class).save(w.outsider(), decision(id, null, List.of(), List.of())))),
                new Named<>("supersede a decision record", w -> new Alone(w.decisionIn(w.s().projectId()), id -> w.s()
                        .bean(AdrService.class).save(w.outsider(), decision(null, w.own(), List.of(id), List.of())))),
                new Named<>("link a decision record to an issue", w -> new Alone(w.s().newIssue("hidden").id(), id -> w.s()
                        .bean(AdrService.class).save(w.outsider(), decision(null, w.own(), List.of(),
                                List.of(new LinkInput("issue", id, false)))))),
                new Named<>("propose a rule for a set", w -> new Alone(w.s().code(), code -> w.s().bean(WorkRuleWriteService.class)
                        .propose(w.outsider(), proposal(w.own(), code, null)))),
                new Named<>("propose a rule instead of another", w -> new Alone(publishedRule(w), id -> w.s()
                        .bean(WorkRuleWriteService.class).propose(w.outsider(), proposal(w.own(), codeOf(w), id)))),
                new Named<>("decide on a proposal", w -> new Alone(w.s().bean(WorkRuleWriteService.class)
                        .propose(Scenario.AUTHOR, proposal(w.s().projectId(), w.s().code(), null)).proposalId(),
                        id -> w.s().bean(WorkRuleWriteService.class).decide(w.outsider(),
                                new RuleDecideCommand(Scenario.uuid(), w.own(), id, "ACCEPT", Scenario.REASON, 0L)))));
    }

    /** One write that no batch takes: the id of what it names and the call for an id. */
    record Alone(String hidden, Function<String, Object> call) {
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9628")
    @ParameterizedTest
    @MethodSource("singles")
    @DisplayName("a review, a decision record and a rule answer for what is hidden as for what is not there")
    void withoutABatch(Named<Alone> write, Scenario s) {
        Alone alone = write.prepare().apply(World.of(s));
        assertSameAnswer(alone.hidden(), alone.call());
    }

    /** The writes that name their project; each is a call for a project. */
    static List<Named<Function<String, Object>>> inAProject() {
        return List.of(
                new Named<>("make an issue", w -> p -> save(w, w.s().create("issue", null, Scenario.issueFieldsIn(p, "New")))),
                new Named<>("move a task", w -> {
                    String own = w.ownTask();
                    return p -> save(w, w.s().edit("task", own, 1, Map.of("project_id", p)));
                }),
                new Named<>("make a decision record", w -> p -> w.s().bean(AdrService.class).save(w.outsider(),
                        decision(null, p, List.of(), List.of()))),
                new Named<>("record a verification", w -> {
                    String own = w.ownIssue();
                    return p -> single(w.s(), w.outsider(), verification(p, "issue", own));
                }),
                new Named<>("make a test case", w -> p -> w.s().bean(TestSyncService.class).saveCase(w.outsider(), caseOf(p, null))),
                new Named<>("acknowledge the rules", w -> p -> w.s().bean(WorkRuleWriteService.class).ack(w.outsider(),
                        new RulesAckCommand(Scenario.uuid(), p, 0L, null))),
                new Named<>("propose a rule", w -> p -> w.s().bean(WorkRuleWriteService.class).propose(w.outsider(),
                        proposal(p, "ANY", null))),
                new Named<>("decide on a rule", w -> p -> w.s().bean(WorkRuleWriteService.class).decide(w.outsider(),
                        new RuleDecideCommand(Scenario.uuid(), p, "ANY-P-0001", "ACCEPT", Scenario.REASON, 0L))),
                new Named<>("publish the rules", w -> p -> w.s().bean(WorkRuleWriteService.class).publish(w.outsider(),
                        new RulesPublishCommand(Scenario.uuid(), p, 0L, Scenario.REASON))),
                batched("choose tests", p -> new BatchOpInput.TestScope(p, "task", "any", "add", null, MILESTONE, null,
                        "CASE", "X-TC-UNIT-0001",
                        null, Scenario.REASON)),
                batched("ask for a waiver", p -> new BatchOpInput.TestWaiver(p, "request", null, MILESTONE, "X-TC-UNIT-0001",
                        "NOT_RUN", null, null, Scenario.REASON)),
                batched("make a tag", p -> new BatchOpInput.TestTag(p, "create", "slow", "Slow", null, Scenario.REASON)),
                batched("make a milestone", p -> new BatchOpInput.Milestone(p, "New", Scenario.REASON, true, null, null, null)));
    }

    private static Named<Function<String, Object>> batched(String name, Function<String, BatchOpInput> write) {
        return new Named<>(name, w -> p -> w.s().bean(BatchService.class).batch(w.outsider(), Scenario.uuid(),
                List.of(write.apply(p))));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9629")
    @ParameterizedTest
    @MethodSource("inAProject")
    @DisplayName("a write into a project without any permission is refused alike whether the project exists or not")
    void aProjectThatIsNotThere(Named<Function<String, Object>> write, Scenario s) {
        World w = World.of(s);
        Function<String, Object> call = write.prepare().apply(w);

        LedgerException hidden = refused(call, s.projectId());

        assertThat(hidden.code()).isEqualTo(TrustCode.SESSION_NOT_GRANTED);
        assertThat(text(hidden, s.projectId())).isEqualTo(text(refused(call, "no-such-project"), "no-such-project"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9859")
    @Test
    @DisplayName("one permission on the project, whichever it is, is enough to be told the missing one")
    void anyPermissionTellsWhatIsMissing(Scenario s) {
        String reader = s.actorWith("read");
        String issue = s.resolvedIssue("seen").id();

        LedgerException refusal = Expect.failure(() -> s.bean(SaveService.class).save(reader,
                s.edit("issue", issue, 2, Map.of("title", "after"))), TrustCode.SESSION_NOT_GRANTED);

        assertThat(refusal.details()).containsEntry("scope", List.of("issue_update")).containsEntry("project", List.of(s.projectId()));
        Expect.fails(() -> s.bean(TransitionService.class).transition(reader, s.move("issue", issue, 2, "VERIFIED", null)),
                TrustCode.VERIFY_NEEDS_REVIEWER_LOGIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9860")
    @Test
    @DisplayName("of two records the first that is hidden or not there is named, so the answer for one does not depend on the other")
    void theFirstOfTwoIsNamed(Scenario s) {
        World w = World.of(s);
        String issue = s.newIssue("hidden").id();
        String task = s.newTask("hidden").id();

        for (String a : List.of(issue, absent(issue))) {
            for (String b : List.of(task, absent(task))) {
                LedgerException refusal = Expect.failure(() -> single(s, w.outsider(), link("issue_task", a, b)), LookupCode.NOT_FOUND);
                assertThat(refusal.args()).as("%s and %s", a, b).containsExactly("issue", a);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9861")
    @Test
    @DisplayName("the call that was answered is refused as before when its session lost every permission, and answered while it has them")
    void aReplayAnswersAsBefore(Scenario s) {
        String actor = s.actorWith("issue_update");
        SaveCommand edit = s.edit("issue", s.newIssue("before").id(), 1, Map.of("title", "after"));
        SaveService saves = s.bean(SaveService.class);
        SaveResult answered = saves.save(actor, edit);
        assertThat(saves.save(actor, edit)).isEqualTo(answered);

        s.bean(GrantService.class).revoke(new RevokeCommand(actor, s.projectId(), "issue_update"),
                TestOwners.OWNER);

        assertThat(Expect.failure(() -> saves.save(actor, edit), TrustCode.SESSION_NOT_GRANTED).details())
                .containsEntry("scope", List.of("issue_update"));
    }

    private static void assertSameAnswer(String hidden, Function<String, Object> call) {
        String absent = absent(hidden);
        assertThat(text(refused(call, hidden), hidden)).isEqualTo(text(refused(call, absent), absent));
    }

    private static LedgerException refused(Function<String, Object> call, String id) {
        return catchThrowableOfType(LedgerException.class, () -> call.apply(id));
    }

    /** Everything a caller is told, with {@code id} replaced. */
    private static String text(LedgerException refusal, String id) {
        String issues = refusal instanceof ValidationException invalid ? invalid.issues().toString() : "";
        return (refusal.code().token() + refusal.args() + refusal.details() + issues).replace(id, "ID");
    }

    /** An id of the same form that nothing has. */
    private static String absent(String id) {
        if (id.length() == 36) {
            return "00000000-0000-4000-8000-000000000000";
        }
        if (id.chars().allMatch(Character::isDigit)) {
            return "999999999";
        }
        return id.matches(".*-\\d{4}") ? id.substring(0, id.length() - 4) + "9999" : id + "X";
    }

    private static Object single(Scenario s, String actor, BatchOpInput op) {
        String key = Scenario.uuid();
        return switch (op) {
            case BatchOpInput.Save o -> s.bean(SaveService.class).save(actor,
                    new SaveCommand(key, o.entity(), o.id(), o.expectedVersion(), o.fields(), o.reason()));
            case BatchOpInput.Transition o -> s.bean(TransitionService.class).transition(actor, new TransitionCommand(key, o.entity(),
                    o.id(), o.expectedVersion(), o.to(), o.reason(), null, null, o.mergedInto()));
            case BatchOpInput.RecordDeliverable o -> s.bean(RecordDeliverableService.class).recordDeliverable(actor,
                    new RecordDeliverableCommand(key, o.targetEntity(), o.targetId(), o.kind(), o.deliverableRef(), o.reason(),
                            o.location(), o.summary(), null, null, null, null));
            case BatchOpInput.RecordCase o -> s.bean(RecordCaseService.class).recordCase(actor,
                    new RecordCaseCommand(key, o.issueId(), o.observation(), o.reason(), null, null, null));
            case BatchOpInput.Link o -> s.bean(LinkService.class).link(actor,
                    new LinkCommand(key, o.kind(), o.a(), o.b(), o.reason(), o.remove()));
            case BatchOpInput.Correct o -> s.bean(CorrectService.class).correct(actor,
                    new CorrectCommand(key, o.historyId(), o.reason()));
            case BatchOpInput.RecordVerification o -> s.bean(RecordVerificationService.class).recordVerification(actor,
                    new RecordVerificationCommand(key, o.projectId(), o.targets(), o.methodSummary(), o.items(), o.result(),
                            o.reason(), null, null, null));
            case BatchOpInput.TestCaseSave o -> s.bean(TestSyncService.class).saveCase(actor, new TestCaseSaveCommand(key,
                    o.projectId(), o.id(), o.expectedVersion(), o.kind(), o.title(), o.purpose(), null, null, null, null, null,
                    null, null, null, null, null, null, o.specIds(), o.reason()));
            // these are written in a batch only
            case BatchOpInput.Milestone _, BatchOpInput.TestScope _, BatchOpInput.TestWaiver _, BatchOpInput.TestTag _ ->
                s.bean(BatchService.class).batch(actor, key, List.of(op));
        };
    }

    private static Object save(World w, SaveCommand command) {
        return w.s().bean(SaveService.class).save(w.outsider(), command);
    }

    private static BatchOpInput edit(World w, String entity, String id, Map<String, String> fields) {
        SaveCommand edit = w.s().edit(entity, id, 1, fields);
        return new BatchOpInput.Save(entity, edit.fields(), Scenario.REASON, id, 1L);
    }

    private static BatchOpInput move(String entity, String id, String to, @Nullable String mergedInto) {
        return new BatchOpInput.Transition(entity, id, 1L, to, Scenario.REASON, null, null, mergedInto, null, null, null, null);
    }

    private static BatchOpInput deliverable(String entity, String id, String kind) {
        return new BatchOpInput.RecordDeliverable(entity, id, kind, "abc", Scenario.REASON, null, "A deliverable", null, null, null,
                null, null, null, null, null);
    }

    private static BatchOpInput link(String kind, String a, String b) {
        return new BatchOpInput.Link(kind, a, b, Scenario.REASON, null);
    }

    private static BatchOpInput correction(String historyId) {
        return new BatchOpInput.Correct(Long.valueOf(historyId), Scenario.REASON, null);
    }

    private static BatchOpInput verification(String project, String entity, String id) {
        return new BatchOpInput.RecordVerification(project, List.of(new TargetInput(entity, id)), "Read it through.", ITEMS, "PASS",
                Scenario.REASON, null, null, null);
    }

    private static TestCaseSaveCommand caseOf(String project, @Nullable String id) {
        return new TestCaseSaveCommand(Scenario.uuid(), project, id, id == null ? null : 0L, id == null ? "UNIT" : null, "Total",
                "Checks the total", null, null, null, null, null, null, null, null, null, null, null, null, Scenario.REASON);
    }

    private static BatchOpInput batched(TestCaseSaveCommand c) {
        return new BatchOpInput.TestCaseSave(Objects.requireNonNull(c.projectId()), c.id(), c.expectedVersion(), c.kind(), c.title(),
                c.purpose(), null, null, null, null, null, null, null, null, null, null, null, null, c.reason());
    }

    private static AdrSaveCommand decision(@Nullable String id, @Nullable String project, List<@Nullable String> supersedes,
            List<@Nullable LinkInput> links) {
        return new AdrSaveCommand(Scenario.uuid(), id, id == null ? null : 0L, project, "Round the total", "Why", "What", null, null,
                null, null, supersedes.isEmpty() ? null : "ACCEPTED", supersedes, null, links, Scenario.REASON);
    }

    private static RuleProposeCommand proposal(String project, String set, @Nullable String overrides) {
        return new RuleProposeCommand(Scenario.uuid(), project, set, "ADD", null, "Rule", "Body", "MUST", List.of("GENERAL"), "ALL",
                "PROCESS", null, null, overrides, Scenario.REASON);
    }

    /** The code of the own project, which is the code of its set of rules. */
    private static String codeOf(World w) {
        String issue = w.ownIssue();
        return issue.substring(0, issue.indexOf('-'));
    }

    /** A rule that the owner published for the project of the scenario alone. */
    private static String publishedRule(World w) {
        String set = w.s().code();
        w.s().bean(WorkRuleDraftService.class).saveDraftAsOwner(set, new DraftInput(null, WorkRuleDraftAction.ADD, "MUST",
                List.of("GENERAL"), "ALL", "PROCESS", null, null, null, 10, "Hidden", "Body"), TestOwners.OWNER);
        w.s().bean(WorkRulePublishService.class).publishAsOwner(set, Scenario.REASON, null, TestOwners.OWNER);
        return set + "-R-0001";
    }

    /** A waiver that the author asked for in the project of the scenario. */
    private static String waiver(World w) {
        Scenario s = w.s();
        String kase = TestRuns.newCase(s, "Waived", MILESTONE).id();
        return ((TestWaiverResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.TestWaiver(s.projectId(), "request", null, MILESTONE, kase, "NOT_RUN", null, null,
                        Scenario.REASON))).results().getFirst()).waiverId();
    }
}
