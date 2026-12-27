// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.system.purpose.Session.operation;
import static org.veridger.system.purpose.Session.with;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.system.InstalledProduct;
import org.veridger.system.purpose.Owner.Input;
import tools.jackson.databind.JsonNode;

/** The rules of a project are read and confirmed in their current revision before the work goes on, as strictly as its owner says. */
@VeridgerKind("E2E")
@ShowsPurpose(Purpose.WORK_RULES)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(SharedInstallation.class)
class WorkRulePurposeTest {

    private static final String UNCONFIRMED = "RULES_NOT_ACKNOWLEDGED";
    private static final Pattern DRAFT_REVISION = Pattern.compile("name=\"expectedDraftRev\" value=\"(\\d+)\"");
    @AutoClose
    private final Ledger ledger;

    WorkRulePurposeTest(InstalledProduct product) {
        ledger = Ledger.of(product);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0107")
    @Test
    @DisplayName("an agent reads the rules, confirms them and does the work")
    void theRulesAreReadAndConfirmed() {
        String project = projectWithRule("read", "ACK");
        Session agent = ledger.hooked(project, Ledger.WORK);

        JsonNode rules = rules(agent);
        assertThat(rules.path("rules").get(0).path("body").asString()).isEqualTo("Open the cart before you report");
        confirm(agent, rules);

        agent.finishes(Unit.TASK, agent.creates(Unit.TASK));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0108")
    @Test
    @DisplayName("a session that did not confirm the rules neither starts, nor goes on, nor reports, nor reviews")
    void unconfirmedRulesStopTheWork() {
        String project = projectWithRule("stop", "ACK");
        Session colleague = agent(project);
        confirm(colleague, rules(colleague));
        String task = colleague.creates(Unit.TASK);
        String finished = colleague.creates(Unit.TASK);
        colleague.finishes(Unit.TASK, finished);
        // the same number in another program is another session: the confirmation of the colleague is not its own
        for (Session session : List.of(agent(project), ledger.hooked("codex", colleague.id(), project, Ledger.WORK_AND_REVIEW))) {
            String evidence = session.evidence("The total of the cart is 90");
            Map<String, Object> newTask = with(Unit.TASK.fields(), Map.of("project_id", project, "reason", Session.REASON));

            assertThat(session.ask("ledger_task_save", newTask).refusal()).isEqualTo(UNCONFIRMED);
            assertThat(session.batch(List.of(operation("save", Map.of("entity", "task", "fields",
                    with(Unit.TASK.fields(), Map.of("project_id", project)))))).refusal()).isEqualTo(UNCONFIRMED);
            assertThat(session.moves(Unit.TASK, task, "ACTIVE", Map.of()).refusal()).isEqualTo(UNCONFIRMED);
            assertThat(session.ask("ledger_record_verification", session.check(Unit.TASK, task, "PASS")).refusal())
                    .isEqualTo(UNCONFIRMED);
            assertThat(session.delivers(Unit.TASK, task, Map.of("attachment_id", evidence, "mark_done", false)).refusal())
                    .isEqualTo(UNCONFIRMED);
            assertThat(session.reviews(Unit.TASK, finished, "VERIFIED", evidence).refusal()).isEqualTo(UNCONFIRMED);
        }
        assertThat(colleague.state(task)).isEqualTo("PLANNED");
        assertThat(colleague.state(finished)).isEqualTo(Unit.TASK.reported());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0109")
    @Test
    @DisplayName("rules that change have to be read again before the work goes on")
    void changedRulesAreReadAgain() {
        String project = projectWithRule("changed", "ACK");
        Session agent = agent(project);
        JsonNode old = rules(agent);
        confirm(agent, old);
        String task = agent.creates(Unit.TASK);

        changeRule(project, old);

        assertThat(agent.moves(Unit.TASK, task, "ACTIVE", Map.of()).refusal()).isEqualTo(UNCONFIRMED);
        JsonNode current = rules(agent);
        assertThat(current.path("rules_rev").asLong()).isGreaterThan(old.path("rules_rev").asLong());
        assertThat(agent.ask("ledger_rules_ack", confirmation(agent, old)).refusal()).isEqualTo("RULES_REV_MISMATCH");
        assertThat(agent.ask("ledger_rules_ack", with(confirmation(agent, old), Map.of("rules_rev", current.path("rules_rev").asLong())))
                .refusal()).as("the new number with the digest of the old text").isEqualTo("RULES_REV_MISMATCH");
        assertThat(agent.moves(Unit.TASK, task, "ACTIVE", Map.of()).refusal()).isEqualTo(UNCONFIRMED);

        confirm(agent, current);
        agent.finishes(Unit.TASK, task);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0110")
    @ParameterizedTest
    @EnumSource(names = {"ISSUE", "TASK"})
    @DisplayName("where the owner asks for it, work is done only when its check covers the current text of each rule")
    void eachRuleIsChecked(Unit unit) {
        String project = projectWithRule("checked_" + unit.token(), "CHECK");
        Session agent = agent(project);
        JsonNode old = rules(agent);
        confirm(agent, old);
        String record = agent.creates(unit);
        String rule = old.path("rules").get(0).path("id").asString();
        agent.checks(unit, record, "PASS");
        assertUnchecked(agent, unit, record);

        checkRule(agent, unit, record, rule);
        changeRule(project, old);
        confirm(agent, rules(agent));
        assertUnchecked(agent, unit, record);

        checkRule(agent, unit, record, rule);
        agent.delivers(unit, record, Map.of("attachment_id", agent.evidence("The total of the cart is 90"))).data();
        assertThat(agent.state(record)).isEqualTo(unit.reported());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0111")
    @Test
    @DisplayName("a detour through a project without rules does not make work done")
    void aDetourThroughAnotherProjectIsNoWayAround() {
        String project = projectWithRule("detour", "CHECK");
        String elsewhere = "unruled";
        ledger.project(elsewhere, Map.of());
        ledger.withoutChecks(elsewhere);
        Session agent = agent(project);
        ledger.grant(agent, elsewhere, Ledger.WORK);
        confirm(agent, rules(agent));
        String task = agent.createsNamedTask("unruled-total");
        agent.checks(Unit.TASK, task, "PASS");
        assertUnchecked(agent, Unit.TASK, task);

        agent.takesTask(task, elsewhere).data();
        agent.delivers(Unit.TASK, task, Map.of("attachment_id", agent.evidence("The change of the total"))).data();
        assertThat(agent.takesTask(task, project).refusal()).isEqualTo("PROJECT_MOVE_FORBIDDEN");
        assertThat(agent.projectOf(task)).isEqualTo(elsewhere);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0112")
    @Test
    @DisplayName("only the owner completes work without the check of a rule, and the work says so with the reason of the owner")
    void onlyTheOwnerGoesPastARule() {
        String project = projectWithRule("waived", "CHECK");
        Session agent = agent(project);
        confirm(agent, rules(agent));
        String task = agent.creates(Unit.TASK);
        String reason = "There is no cart in this part of the shop";
        agent.checks(Unit.TASK, task, "PASS");

        agent.delivers(Unit.TASK, task, Map.of("attachment_id", agent.evidence("The change"), "rules_waived_reason", reason)).refusal();
        assertUnchecked(agent, Unit.TASK, task);

        ledger.owner().completes(task, agent.version(task), List.of(new Input("rulesWaivedReason", reason)));

        JsonNode reported = agent.completion(task);
        assertThat(reported.path("changes").path("rules_waived").get(1).asString()).isEqualTo(reason);
        assertThat(reported.path("author_id").asString()).isEqualTo("user:owner");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0113")
    @Test
    @DisplayName("where the owner enforces nothing the work goes on, and each answer tells that the rules are unread")
    void withoutEnforcementTheWorkGoesOn() {
        String project = projectWithRule("free", "NONE");
        Session agent = agent(project);

        JsonNode saved = agent.does("ledger_task_save", with(Unit.TASK.fields(), Map.of("project_id", project, "reason", Session.REASON)));

        assertThat(saved.path("rules_notice").get(0).path("project_id").asString()).isEqualTo(project);
        agent.finishes(Unit.TASK, saved.path("id").asString());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0114")
    @Test
    @DisplayName("a rule that an agent proposes holds only after another session accepted and published it")
    void nobodyMakesTheirOwnRules() {
        String project = projectWithRule("proposed", "ACK");
        List<String> ruleWork = List.of("read", "rule_propose", "rule_publish");
        Session proposer = ledger.session(project, ruleWork);
        Session publisher = ledger.session(project, ruleWork);
        JsonNode before = rules(proposer);
        confirm(proposer, before);
        confirm(publisher, before);
        String proposal = proposer.does("ledger_rule_propose", with(rule("Close the cart"), Map.of("project_id", project,
                "set_code", project.toUpperCase(Locale.ROOT), "action", "ADD", "phases", List.of("BEFORE_COMPLETE"),
                "kind", "PROCESS", "reason", Session.REASON))).path("proposal_id").asString();
        Map<String, Object> accepted = Map.of("project_id", project, "proposal_id", proposal, "decision", "ACCEPT",
                "expected_version", proposer.does("ledger_rule_drafts", Map.of("project_id", project)).path("pending_proposals").get(0)
                        .path("version").asLong(), "reason", Session.REASON);

        assertThat(proposer.ask("ledger_rule_decide", accepted).refusal()).isEqualTo("SAME_SESSION");
        long draft = publisher.does("ledger_rule_decide", accepted).path("draft_rev").asLong();
        Map<String, Object> publication = Map.of("project_id", project, "expected_draft_rev", draft, "reason", Session.REASON);
        assertThat(proposer.ask("ledger_rules_publish", publication).refusal()).isEqualTo("SAME_SESSION");
        assertThat(rules(proposer)).as("the rules before the publication").isEqualTo(before);

        publisher.does("ledger_rules_publish", publication);
        assertThat(rules(proposer).path("rules")).hasSize(2);
    }

    /** No way of reporting is open while the check of a rule is missing: a deliverable, alone or in a batch, or a change of state. */
    private static void assertUnchecked(Session agent, Unit unit, String record) {
        Map<String, String> evidence = Map.of("attachment_id", agent.evidence("The change of the total"));
        assertThat(agent.delivers(unit, record, evidence).refusal()).isEqualTo("RULES_UNCHECKED");
        assertThat(agent.batch(List.of(operation("record_deliverable", with(agent.deliverable(unit, record), evidence)))).refusal())
                .isEqualTo("RULES_UNCHECKED");
        agent.delivers(unit, record, with(evidence, Map.of("mark_done", false))).data();
        assertThat(agent.moves(unit, record, unit.reported(), evidence).refusal()).isEqualTo("RULES_UNCHECKED");
        assertThat(agent.state(record)).isNotEqualTo(unit.reported());
    }

    private static void checkRule(Session agent, Unit unit, String record, String rule) {
        agent.does("ledger_record_verification", with(agent.check(unit, record, "PASS"),
                Map.of("items", List.of(with(Session.checkItem("PASS"), Map.of("rule_id", rule))))));
    }

    private static JsonNode rules(Session session) {
        return session.does("ledger_rules", Map.of("project", session.project(), "include_text", true));
    }

    private static void confirm(Session session, JsonNode rules) {
        session.does("ledger_rules_ack", confirmation(session, rules));
    }

    private static Map<String, Object> confirmation(Session session, JsonNode rules) {
        return Map.of("project_id", session.project(), "rules_rev", rules.path("rules_rev").asLong(),
                "rules_sha256", rules.path("rules_sha256").asString());
    }

    /** A project whose owner enforces its rules as told and has published one that has to be checked before the work is done. */
    private String projectWithRule(String project, String enforcement) {
        ledger.project(project, Map.of("rules_enforce", enforcement));
        publish(project, List.of(new Input("action", "ADD")), rule("Open the cart before you report"));
        return project;
    }

    private void changeRule(String project, JsonNode published) {
        String id = published.path("rules").get(0).path("id").asString();
        publish(project, List.of(new Input("action", "CHANGE"), new Input("ruleId", id)), rule("Open two carts before you report"));
    }

    private static Map<String, String> rule(String body) {
        return Map.of("title", "Look at the cart", "body", body, "level", "MUST", "role", "ALL");
    }

    private void publish(String project, List<Input> action, Map<String, String> rule) {
        String page = "/projects/" + project + "/rules";
        List<Input> draft = Stream.of(action.stream(), Stream.of(new Input("phases", "BEFORE_COMPLETE"),
                        new Input("kindCode", "PROCESS"), new Input("operationKey", UUID.randomUUID().toString()),
                        shownDrafts(page)),
                rule.entrySet().stream().map(field -> new Input(field.getKey(), field.getValue()))).flatMap(inputs -> inputs).toList();
        ledger.owner().send(page, page + "/drafts", draft);
        ledger.owner().send(page, page + "/publish", List.of(shownDrafts(page + "?tab=publish"),
                new Input("reason", "The rule of the shop")));
    }

    /** The revision of the drafts that the forms of a page send. */
    private Input shownDrafts(String page) {
        Matcher revision = DRAFT_REVISION.matcher(ledger.owner().page(page));
        assertThat(revision.find()).as("a form on the drafts in %s", page).isTrue();
        return new Input("expectedDraftRev", revision.group(1));
    }

    private Session agent(String project) {
        return ledger.session(project, Ledger.WORK_AND_REVIEW);
    }
}
