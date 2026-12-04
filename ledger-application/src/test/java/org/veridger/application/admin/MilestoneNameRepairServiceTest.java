// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.MilestoneNameRepairService.Renamed;
import org.veridger.application.read.ListService;
import org.veridger.application.read.ListService.CriteriaQuery;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.OwnerAuditRepository;
import org.veridger.domain.model.OwnerAuditEntry;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.TextRule;
import org.veridger.testing.TestOwners;

/**
 * The repair of milestone names that the name rule cannot address, on the rows the upgrade that unified project versions and
 * milestones leaves: a version name of up to 120 characters and release criterion milestone names with white space at an end or
 * of white space only, next to milestones whose names already hold.
 */
@LedgerServiceTest
class MilestoneNameRepairServiceTest {

    private static final String LONG = "L".repeat(110);

    private static void insertMilestone(Scenario s, String id, String name, String description, String status) {
        s.ctx().jdbc().sql("""
                INSERT INTO milestone (id, project_id, name, description, status)
                VALUES (:id, :project, :name, :description, :status)
                """).param("id", id).param("project", s.projectId()).param("name", name)
                .param("description", description).param("status", status).update();
    }

    private static void insertCriterion(Scenario s, String id, String milestoneId, String milestoneName, String code) {
        s.ctx().jdbc().sql("""
                INSERT INTO milestone_criterion (id, id_key, project_id, milestone_name, code, criterion_text, state, version,
                                                 created_by, milestone_id)
                VALUES (:id, :idKey, :project, :name, :code, 'carried gate', 'UNKNOWN', 1, 'claude:legacy', :milestoneId)
                """).param("id", id).param("idKey", id.toUpperCase(Locale.ROOT)).param("project", s.projectId())
                .param("name", milestoneName).param("code", code).param("milestoneId", milestoneId).update();
    }

    @Test
    @DisplayName("I0176-02: carried-over names that the name rule cannot address get deterministic unique names, criteria follow, the old names are audited, and the milestones are managed by name afterwards")
    void carriedOverNamesBecomeAddressable(Scenario s) {
        String project = s.projectId();
        MilestoneService service = s.bean(MilestoneService.class);
        MilestoneRepository milestones = s.bean(MilestoneRepository.class);
        service.add(project, "1.0", "current");
        service.add(project, "L".repeat(100), null);
        String current = milestones.find(project, "1.0").orElseThrow().id();
        s.newCriterion("cur", "1.0", "GATE-A");
        insertMilestone(s, "ms-blank", "   ", null, "ARCHIVED");
        insertMilestone(s, "ms-ideo", "2.0　", null, "ACTIVE");
        insertMilestone(s, "ms-long", LONG, "legacy version", "ACTIVE");
        insertMilestone(s, "ms-trail", "1.0 ", null, "CLOSED");
        insertMilestone(s, "ms-ws-lead", " 1.0", null, "ACTIVE");
        String carried = s.criterionId("carried");
        insertCriterion(s, carried, "ms-ws-lead", " 1.0", "GATE-A");
        // before the repair a lookup by the normalised name reaches another milestone than the carried one
        assertThat(milestones.find(project, TextRule.MILESTONE_NAME.required(" 1.0")).orElseThrow().id()).isEqualTo(current);

        List<Renamed> renamed = s.bean(MilestoneNameRepairService.class).repair(TestOwners.OWNER);

        String cutLong = "L".repeat(96) + " (2)";
        assertThat(renamed).containsExactly(
                new Renamed(project, "ms-blank", "   ", "milestone"),
                new Renamed(project, "ms-ideo", "2.0　", "2.0"),
                new Renamed(project, "ms-long", LONG, cutLong),
                new Renamed(project, "ms-trail", "1.0 ", "1.0 (2)"),
                new Renamed(project, "ms-ws-lead", " 1.0", "1.0 (3)"));
        List<MilestoneRepository.Entry> all = milestones.list(List.of(project), true);
        assertThat(all).hasSize(7).allSatisfy(row -> assertThat(TextRule.MILESTONE_NAME.isNormalized(row.name()))
                .as(row.id()).isTrue());
        Set<String> names = new HashSet<>();
        all.forEach(row -> assertThat(names.add(row.name())).as("unique " + row.name()).isTrue());
        assertThat(milestones.findById(project, "ms-blank").orElseThrow().status()).isEqualTo(MilestoneStatus.ARCHIVED);
        assertThat(milestones.findById(project, "ms-trail").orElseThrow().status()).isEqualTo(MilestoneStatus.CLOSED);
        assertThat(milestones.findById(project, "ms-long").orElseThrow().description()).isEqualTo("legacy version");
        assertThat(milestones.find(project, "1.0").orElseThrow().id()).isEqualTo(current);
        assertThat(s.criterion(carried).milestone()).isEqualTo("1.0 (3)");

        List<OwnerAuditEntry> audit = s.bean(OwnerAuditRepository.class).findBySubjectOrderById(project).stream()
                .filter(row -> row.operation() == OwnerAction.MILESTONE_RENAMED).toList();
        assertThat(audit).hasSize(5).allSatisfy(row -> assertThat(row.actor()).isEqualTo(TestOwners.OWNER.value()));
        assertThat(audit).extracting(OwnerAuditEntry::detail).contains(
                "milestone_id=ms-ws-lead old_name=\" 1.0\" new_name=\"1.0 (3)\"",
                "milestone_id=ms-long old_name=\"" + LONG + "\" new_name=\"" + cutLong + "\"");

        // every carried milestone is now reached by its name: filtered, renamed, given a criterion
        assertThat(s.bean(ListService.class).criteria(new CriteriaQuery(project, null, "1.0 (3)", 50, null)).items())
                .extracting(ListService.CriterionItem::id).containsExactly(carried);
        service.update(project, "1.0 (3)", "1.0-legacy", null);
        assertThat(milestones.findById(project, "ms-ws-lead").orElseThrow().name()).isEqualTo("1.0-legacy");
        assertThat(s.criterion(carried).milestone()).isEqualTo("1.0-legacy");
        assertThat(s.criterion(s.newCriterion("long", cutLong, "GATE-L").id()).milestone()).isEqualTo(cutLong);
        assertThat(milestones.find(project, "2.0").orElseThrow().id()).isEqualTo("ms-ideo");

        // a second run finds nothing to do and writes nothing
        assertThat(s.bean(MilestoneNameRepairService.class).repair(TestOwners.OWNER)).isEmpty();
        assertThat(s.bean(OwnerAuditRepository.class).findBySubjectOrderById(project).stream()
                .filter(row -> row.operation() == OwnerAction.MILESTONE_RENAMED)).hasSize(5);
    }

    @Test
    @DisplayName("I0176-03: the name is stripped and cut by code points, blank becomes the fallback, and the lowest free suffix keeps it unique within the limit")
    void namesAreNormalisedByTheRule() {
        assertThat(MilestoneNameRepairService.normalized(" \t ")).isEqualTo("milestone");
        assertThat(MilestoneNameRepairService.normalized(" 1.0\n")).isEqualTo("1.0");
        String astral = "🚀".repeat(101);
        String cut = MilestoneNameRepairService.normalized(astral);
        assertThat(cut.codePointCount(0, cut.length())).isEqualTo(100);
        assertThat(cut).isEqualTo("🚀".repeat(100));
        assertThat(MilestoneNameRepairService.normalized("A".repeat(99) + " B")).isEqualTo("A".repeat(99));
        assertThat(MilestoneNameRepairService.uniqueName("v", Set.of())).isEqualTo("v");
        assertThat(MilestoneNameRepairService.uniqueName("v", Set.of("v", "v (2)"))).isEqualTo("v (3)");
        String hundred = "x".repeat(100);
        String unique = MilestoneNameRepairService.uniqueName(hundred, Set.of(hundred));
        assertThat(unique).isEqualTo("x".repeat(96) + " (2)");
        assertThat(TextRule.MILESTONE_NAME.isNormalized(unique)).isTrue();
    }
}
