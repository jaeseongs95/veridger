// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.read.HistoryService;
import org.veridger.application.read.HistoryService.HistoryPage;
import org.veridger.application.read.HistoryService.HistoryQuery;
import org.veridger.application.read.HistoryService.HistoryView;
import org.veridger.application.read.McpQueryReadService;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.CorrectCommand;
import org.veridger.application.write.CorrectService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.domain.rule.Scope;

/**
 * The history of a project shows every row of the project to whoever may read it, with {@code (hidden)} in the place of the id
 * of a record or project that the reader may not read, wherever the ledger itself writes ids.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class HiddenHistoryIdsTest {

    private static final String[] ALL = Scope.assignable().stream().map(Scope::token).toArray(String[]::new);

    /** The project of the scenario, which everybody here reads, and another one that only {@code insider} reads too. */
    private record World(Scenario s, String other, String insider, String outsider) {

        static World of(Scenario s) {
            String other = s.otherProject();
            s.grant(Scenario.AUTHOR, s.projectId(), ALL);
            s.grant(Scenario.AUTHOR, other, ALL);
            String insider = s.actorWith("read");
            s.grant(insider, other, "read");
            return new World(s, other, insider, s.actorWith("read"));
        }

        String issueThere() {
            return save("issue", null, Scenario.issueFieldsIn(other, "There"));
        }

        String taskThere(@Nullable String id) {
            return save("task", id, Scenario.taskFieldsIn(other, "There"));
        }

        String specThere() {
            Map<String, String> fields = s.specFields("There");
            fields.put("project_id", other);
            return save("spec", null, fields);
        }

        private String save(String entity, @Nullable String id, Map<String, String> fields) {
            return s.bean(SaveService.class).save(Scenario.AUTHOR, s.create(entity, id, fields)).id();
        }

        List<HistoryView> rows(String reader, @Nullable String entity, @Nullable String entityId) {
            return page(reader, entity, entityId, 200).items();
        }

        HistoryPage page(String reader, @Nullable String entity, @Nullable String entityId, int rows) {
            return page(reader, entity, entityId, rows, true);
        }

        HistoryPage page(String reader, @Nullable String entity, @Nullable String entityId, int rows,
                @Nullable Boolean includeBefore) {
            return s.bean(McpQueryReadService.class).history(reader, new HistoryQuery(null, null, null, entity, entityId,
                    s.projectId(), null, null, null, null, includeBefore, rows, null));
        }
    }

    /** A link from the project of the scenario into the other one. */
    record Far(String kind, String entity, Function<World, String> near, Function<World, String> far, String suffix) {
        private Far(String kind, String entity, Function<World, String> near, Function<World, String> far) {
            this(kind, entity, near, far, "");
        }

        @Override
        public String toString() {
            return kind;
        }
    }

    static List<Far> links() {
        Function<World, String> issue = w -> w.s().newIssue("near").id();
        Function<World, String> criterion = w -> w.s().newCriterion("N", "r", "near").id();
        Function<World, String> issueThere = World::issueThere;
        return List.of(
                new Far("issue_task", "issue_task", issue, w -> w.taskThere(null)),
                new Far("issue_spec", "issue_spec", issue, World::specThere),
                new Far("spec_task", "spec_task", w -> w.s().newSpec("near").id(), w -> w.taskThere(null)),
                new Far("same_site", "issue_relation", issue, issueThere, "|same_site"),
                new Far("criterion_task", "criterion_link", criterion, w -> w.taskThere(null)),
                new Far("criterion_issue", "criterion_link", criterion, issueThere),
                new Far("criterion_spec", "criterion_link", criterion, World::specThere));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9619")
    @ParameterizedTest
    @MethodSource("links")
    @DisplayName("the rows of a link, its end and its correction keep their own end and hide the one in a project that the reader may not read")
    void theFarEndOfALink(Far link, Scenario s) {
        World w = World.of(s);
        String near = link.near().apply(w);
        String far = link.far().apply(w);
        LinkService links = s.bean(LinkService.class);
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), link.kind(), near, far, Scenario.REASON, null));
        long unlinked = links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), link.kind(), near, far, "takes " + far + " away",
                true)).historyId();
        s.bean(CorrectService.class).correct(Scenario.AUTHOR, new CorrectCommand(Scenario.uuid(), unlinked, Scenario.REASON));
        String key = near + "|" + far + link.suffix();

        List<HistoryView> open = w.rows(w.insider(), link.entity(), null);
        List<HistoryView> hidden = w.rows(w.outsider(), link.entity(), null);

        assertThat(open).extracting(HistoryView::entityId).hasSize(3).containsOnly(key);
        assertThat(ids(open.get(1))).contains(far);
        assertThat(hidden).extracting(HistoryView::entityId).hasSize(3).containsOnly(near + "|(hidden)" + link.suffix());
        assertThat(hidden).allSatisfy(row -> assertThat(ids(row)).doesNotContain(far));
        assertThat(ids(hidden.get(1))).contains(near).contains("\"(hidden)\"");
        assertThat(hidden.get(1).reason()).as("what a person wrote").isEqualTo("takes " + far + " away");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9620")
    @ParameterizedTest
    @MethodSource("links")
    @DisplayName("asking for the key of a link into a hidden project answers as asking for a key that nothing has")
    void theKeyOfALink(Far link, Scenario s) {
        World w = World.of(s);
        String near = link.near().apply(w);
        String far = link.far().apply(w);
        LinkService links = s.bean(LinkService.class);
        for (Boolean remove : List.of(false, true)) {
            links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), link.kind(), near, far, Scenario.REASON, remove));
        }
        String key = near + "|" + far + link.suffix();

        assertThat(w.page(w.insider(), null, key, 1).items()).hasSize(1);
        assertThat(w.page(w.outsider(), null, key, 1)).isEqualTo(w.page(w.outsider(), null, near + "|nothing" + link.suffix(), 1));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9621")
    @Test
    @DisplayName("a merge into an issue of a hidden project hides that issue, and one into an issue of the own project does not")
    void theTargetOfAMerge(Scenario s) {
        World w = World.of(s);
        String source = s.newIssue("near").id();
        String there = w.issueThere();
        String here = s.newIssue("here").id();
        String local = s.newIssue("local").id();
        TransitionService transitions = s.bean(TransitionService.class);
        for (List<String> merge : List.of(List.of(source, there), List.of(local, here))) {
            transitions.transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "issue", merge.get(0), 1L, "MERGED",
                    Scenario.REASON, null, null, merge.get(1)));
        }

        assertThat(ids(w.rows(w.insider(), "issue", source).getLast())).contains(there);
        assertThat(ids(w.rows(w.outsider(), "issue", source).getLast())).doesNotContain(there).contains("\"(hidden)\"");
        assertThat(ids(w.rows(w.outsider(), "issue", local).getLast())).contains(here).doesNotContain("(hidden)");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9622")
    @Test
    @DisplayName("a record that came from a hidden project does not say from which one")
    void theProjectThatARecordCameFrom(Scenario s) {
        World w = World.of(s);
        String task = w.taskThere("moved-" + Scenario.uuid());
        s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("task", task, 1, Map.of("project_id", s.projectId())));

        String open = ids(w.rows(w.insider(), "task", task).getLast());
        String hidden = ids(w.rows(w.outsider(), "task", task).getLast());

        assertThat(open).contains("\"" + w.other() + "\"");
        assertThat(hidden).doesNotContain("\"" + w.other() + "\"").contains("\"" + s.projectId() + "\"").contains("\"(hidden)\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9623")
    @ParameterizedTest(name = "include_before = {0}")
    @NullSource
    @ValueSource(booleans = {false, true})
    @DisplayName("a criterion that came from a hidden project does not name the milestone it had there, by its id or its name, whether or not before_data is asked for")
    void theMilestoneThatACriterionCameFrom(@Nullable Boolean includeBefore, Scenario s) {
        World w = World.of(s);
        MilestoneService milestones = s.bean(MilestoneService.class);
        milestones.add(w.other(), "there", null);
        s.ensureMilestone("here");
        Map<String, String> fields = s.criterionFields("there", "C1");
        fields.put("project_id", w.other());
        String criterion = w.save("criterion", s.criterionId("moved"), fields);
        String there = s.criterion(criterion).milestoneId();
        s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("criterion", criterion, 1,
                Map.of("project_id", s.projectId(), "milestone", "here")));
        String here = s.criterion(criterion).milestoneId();

        String open = ids(w.page(w.insider(), "criterion", criterion, 200, includeBefore).items().getLast());
        String hidden = ids(w.page(w.outsider(), "criterion", criterion, 200, includeBefore).items().getLast());

        assertThat(open).contains(there).contains(here).contains("\"there\"");
        assertThat(hidden).doesNotContain(there).doesNotContain("\"there\"").contains(here).contains("\"here\"")
                .contains("\"(hidden)\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9624")
    @ParameterizedTest(name = "include_before = {0}")
    @NullSource
    @ValueSource(booleans = {false, true})
    @DisplayName("a specification that came from a hidden project does not name the parent it had there, whether or not before_data is asked for")
    void theParentThatASpecificationCameFrom(@Nullable Boolean includeBefore, Scenario s) {
        World w = World.of(s);
        String there = w.specThere();
        String here = s.newSpec("here").id();
        Map<String, String> fields = s.specFields("Moved");
        fields.put("project_id", w.other());
        fields.put("parent_id", there);
        String spec = w.save("spec", "moved-" + Scenario.uuid(), fields);
        s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("spec", spec, 1,
                Map.of("project_id", s.projectId(), "parent_id", here)));

        String open = ids(w.page(w.insider(), "spec", spec, 200, includeBefore).items().getLast());
        String hidden = ids(w.page(w.outsider(), "spec", spec, 200, includeBefore).items().getLast());

        assertThat(open).contains("\"" + there + "\"").contains("\"" + here + "\"");
        assertThat(hidden).doesNotContain(there).contains("\"" + here + "\"").contains("\"(hidden)\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9625")
    @Test
    @DisplayName("the owner sees every id, and a page without a hidden one is the same for a reader and the owner")
    void theOwnerSeesEverything(Scenario s) {
        World w = World.of(s);
        String task = w.taskThere(null);
        String issue = s.newIssue("near").id();
        s.bean(LinkService.class).link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "issue_task", issue, task, Scenario.REASON,
                null));
        HistoryQuery all = new HistoryQuery(null, null, null, null, null, s.projectId(), null, null, null, null, true, 200, null);

        List<HistoryView> owner = s.bean(HistoryService.class).history(all).items();

        assertThat(owner).extracting(HistoryView::entityId).contains(issue + "|" + task);
        assertThat(w.rows(w.insider(), null, null)).isEqualTo(owner);
        assertThat(w.rows(w.outsider(), null, null)).hasSameSizeAs(owner);
    }

    /** What a row shows in the fields that the ledger itself writes. */
    private static String ids(HistoryView row) {
        return row.entityId() + row.changes().text() + (row.beforeData() == null ? "" : row.beforeData().text());
    }
}
