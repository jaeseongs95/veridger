// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.system.purpose.Session.operation;
import static org.veridger.system.purpose.Session.with;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.system.InstalledProduct;
import org.veridger.system.purpose.Owner.Input;
import tools.jackson.databind.JsonNode;

/** The history tells who changed what and when, and what is written there stays as it was written. */
@VeridgerKind("E2E")
@ShowsPurpose(Purpose.HISTORY)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(SharedInstallation.class)
class HistoryPurposeTest {

    private static final Pattern SENDING_FORM = Pattern.compile("<form method=\"post\" action=\"([^\"]+)\"");
    @AutoClose
    private final Ledger ledger;

    HistoryPurposeTest(InstalledProduct product) {
        ledger = Ledger.of(product);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0057")
    @Test
    @DisplayName("each change tells who made it, when and why, and what was there before and after")
    void eachChangeIsTold() {
        String project = project("told");
        Session writer = ledger.hooked(project, Ledger.WORK);
        Session editor = ledger.hooked(project, Ledger.WORK);
        String task = writer.creates(Unit.TASK);
        String title = "Subtract every discount";
        Instant before = Instant.now();

        editor.does("ledger_task_save", Map.of("id", task, "expected_version", 1, "title", title, "reason", "There are two discounts"));
        writer.finishes(Unit.TASK, task);

        List<JsonNode> entries = writer.history(task).valueStream().toList();
        assertThat(entries).extracting(entry -> entry.path("op").asString()).startsWith("CREATE", "EDIT").contains("TRANSITION");
        assertThat(entries.getFirst().path("author_id").asString()).isEqualTo(writer.author());
        JsonNode edit = entries.get(1);
        assertThat(edit.path("author_id").asString()).isEqualTo(editor.author());
        assertThat(edit.path("reason").asString()).isEqualTo("There are two discounts");
        assertThat(Instant.parse(edit.path("at").asString())).isBetween(before.minusSeconds(1), Instant.now().plusSeconds(1));
        assertThat(edit.path("changes").path("title")).extracting(JsonNode::asString)
                .containsExactly(Unit.TASK.fields().get("title").toString(), title);
        assertThat(edit.path("before_data").path("title").asString()).isEqualTo(Unit.TASK.fields().get("title"));
        JsonNode report = entries.stream().filter(entry -> "TRANSITION".equals(entry.path("op").asString())).toList().getLast();
        assertThat(report.path("author_id").asString()).isEqualTo(writer.author());
        assertThat(report.path("to_state").asString()).isEqualTo(Unit.TASK.reported());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0058")
    @Test
    @DisplayName("a correction is an entry of its own and leaves the corrected one as it was")
    void aCorrectionReplacesNothing() {
        String project = project("corrected");
        Session agent = agent(project);
        String task = agent.creates(Unit.TASK);
        long wrong = agent.edits(Unit.TASK, task, Map.of("title", "Add the discount")).path("history_id").asLong();
        List<JsonNode> before = everything(agent);

        long correction = agent.does("ledger_correct", Map.of("history_id", wrong, "reason", "It has to be subtracted"))
                .path("history_id").asLong();

        List<JsonNode> after = everything(agent);
        assertThat(after).startsWith(before.toArray(JsonNode[]::new)).hasSize(before.size() + 1);
        assertThat(after.getLast().path("id").asLong()).isEqualTo(correction);
        assertThat(after.getLast().path("corrects_id").asLong()).isEqualTo(wrong);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0059")
    @Test
    @DisplayName("nothing that agents and the owner do afterwards changes an entry that is written")
    void writtenEntriesStay() {
        String project = project("kept");
        Session agent = agent(project);
        Session reviewer = agent(project);
        String milestone = createSpring(agent);
        String task = agent.does("ledger_task_save", with(Unit.TASK.fields(), Map.of("project_id", project, "milestone", "Spring",
                "reason", Session.REASON))).path("id").asString();
        long check = agent.checks(Unit.TASK, task, "PASS");
        agent.finishes(Unit.TASK, task);
        long approval = reviewer.reviews(Unit.TASK, task, "VERIFIED", reviewer.evidence("It is 90")).data().path("history_id").asLong();
        List<JsonNode> written = everything(agent);
        assertThat(written).hasSizeGreaterThan(5);

        reviewer.does("ledger_review_correct", Map.of("history_id", approval, "reason", "The wrong cart was opened"));
        reviewer.reviews(Unit.TASK, task, Unit.TASK.working(), reviewer.evidence("It is 100")).data();
        agent.does("ledger_correct", Map.of("history_id", check, "reason", "The wrong cart was opened"));
        agent.edits(Unit.TASK, task, Map.of("title", "Another title"));
        agent.batch(List.of(operation("milestone", Map.of("project_id", project, "milestone_id", milestone, "name", "Summer",
                "expected_version", agent.milestoneVersion("Spring"), "unlink_items", Map.of("task", List.of(task)))))).data();
        ledger.owner().send("/grants", "/grants/revoke", List.of(new Input("author", reviewer.author())));

        assertThat(everything(agent)).startsWith(written.toArray(JsonNode[]::new)).hasSizeGreaterThan(written.size());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0060")
    @Test
    @DisplayName("no tool takes an entry of the history but the two that add a correction")
    void noToolChangesAnEntry() {
        assertThat(ledger.product().tools().entrySet().stream().filter(tool -> tool.getValue().stream()
                .anyMatch(argument -> argument.startsWith("history_"))).map(Map.Entry::getKey))
                .containsExactlyInAnyOrder("ledger_correct", "ledger_review_correct");
        assertThat(ledger.product().cli("--help").lines().map(line -> line.strip().split(" ", 2)[0]))
                .as("the commands of the owner").contains("migrate", "grant").noneMatch(command -> command.contains("history"));
        assertThat(SENDING_FORM.matcher(ledger.owner().page("/history")).results().map(form -> form.group(1)))
                .as("what the page of the history can send").contains("/logout").noneMatch(target -> target.contains("history"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0061")
    @Test
    @DisplayName("the history shows a milestone under the name that it had at that time")
    void aRenamedMilestoneKeepsItsOldName() {
        String project = project("renamed");
        Session agent = agent(project);
        String milestone = createSpring(agent);
        String task = agent.does("ledger_task_save", with(Unit.TASK.fields(), Map.of("project_id", project, "milestone", "Spring",
                "reason", Session.REASON))).path("id").asString();

        ledger.owner().send("/milestones?project=" + project, "/milestones/edit", List.of(new Input("project", project),
                new Input("milestoneId", milestone), new Input("version", String.valueOf(agent.milestoneVersion("Spring"))),
                new Input("name", "Summer"), new Input("description", "")));
        agent.edits(Unit.TASK, task, Map.of("title", "Subtract every discount"));

        assertThat(agent.reads(Unit.TASK, task).path("milestones").get(0).path("name").asString()).isEqualTo("Summer");
        JsonNode entries = agent.history(task);
        assertThat(entries.get(0).path("changes").path("milestone").get(1).asString()).isEqualTo("Spring");
        String shown = "/history?project=" + project + "&entityId=" + task + "&op=";
        assertThat(ledger.owner().page(shown + "CREATE")).contains("Spring");
        assertThat(ledger.owner().page(shown + "EDIT")).contains("Summer");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0062")
    @Test
    @DisplayName("the same request sent twice is done and told once, and a refused one is not told")
    void aRepeatedRequestIsToldOnce() {
        String project = project("once");
        Session agent = agent(project);
        Map<String, Object> request = with(Unit.TASK.fields(), Map.of("project_id", project, "reason", Session.REASON,
                "operationKey", UUID.randomUUID().toString()));

        JsonNode first = agent.does("ledger_task_save", request);
        JsonNode second = agent.does("ledger_task_save", request);
        assertThat(second.path("id")).isEqualTo(first.path("id"));
        assertThat(second.path("history_id")).isEqualTo(first.path("history_id"));
        assertThat(agent.ask("ledger_task_save", with(request, Map.of("title", "Something else"))).refusal())
                .isEqualTo("OPERATION_CONFLICT");
        agent.moves(Unit.TASK, first.path("id").asString(), "VERIFIED", Map.of()).refusal();

        assertThat(everything(agent)).extracting(entry -> entry.path("entity_id").asString())
                .containsExactly(first.path("id").asString());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0063")
    @Test
    @DisplayName("a list that does not show everything says so and leads to the rest")
    void aCutListSaysSo() {
        String project = project("cut");
        Session agent = agent(project);
        String task = agent.creates(Unit.TASK);
        for (String title : List.of("First title", "Second title", "Third title")) {
            agent.edits(Unit.TASK, task, Map.of("title", title));
        }

        JsonNode page = agent.does("ledger_history", Map.of("project", project, "max_rows", 1));
        Instant from = Instant.parse(page.path("at_from").asString());
        assertThat(from).as("the start of the period that a list without one holds")
                .isBetween(Instant.now().minus(Duration.ofDays(8)), Instant.now().minus(Duration.ofDays(6)));
        assertThat(page.path("truncated").asBoolean()).isTrue();
        List<JsonNode> read = new ArrayList<>(page.path("items").valueStream().toList());
        while (page.path("truncated").asBoolean()) {
            page = agent.does("ledger_history", Map.of("project", project, "max_rows", 1, "cursor", page.path("next_cursor").asString()));
            read.addAll(page.path("items").valueStream().toList());
        }
        assertThat(read).hasSize(4).isEqualTo(agent.does("ledger_history", Map.of("project", project)).path("items").valueStream().toList());
    }

    /** Every entry of the project of the session with the state before each change, from the first one on. */
    private static List<JsonNode> everything(Session session) {
        JsonNode page = session.does("ledger_history", Map.of("project", session.project(), "include_before", true, "max_rows", 200));
        assertThat(page.path("truncated").asBoolean()).as("whether entries are left out").isFalse();
        return page.path("items").valueStream().toList();
    }

    /** Creates the milestone Spring in the project of the session and answers its id. */
    private static String createSpring(Session session) {
        return session.batch(List.of(operation("milestone", Map.of("project_id", session.project(), "name", "Spring", "create", true))))
                .data().path("results").get(0).path("milestone_id").asString();
    }

    private String project(String id) {
        ledger.project(id, Map.of());
        return id;
    }

    private Session agent(String project) {
        return ledger.session(project, Ledger.WORK_AND_REVIEW);
    }
}
