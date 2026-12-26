// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneNameRepairService.Renamed;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.read.ListService;
import org.veridger.application.read.ListService.CriteriaQuery;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.OwnerAuditRepository;
import org.veridger.domain.model.OwnerAuditEntry;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TextRule;
import org.veridger.testing.TestOwners;
import org.veridger.testing.database.LockWaits;

/**
 * The repair of milestone names that the name rule cannot address, on the rows the upgrade that unified project versions and
 * milestones leaves: a version name of up to 120 characters and release criterion milestone names with white space at an end or
 * of white space only, next to milestones whose names already hold.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class MilestoneNameRepairServiceTest {

    private static final String LONG = "L".repeat(110);

    private static void insertMilestone(Scenario s, String id, String name, @Nullable String description, String status) {
        insertMilestone(s, s.projectId(), id, name, description, status);
    }

    private static void insertMilestone(Scenario s, String project, String id, String name, @Nullable String description,
            String status) {
        s.ctx().jdbc().sql("""
                INSERT INTO milestone (id, project_id, name, description, status, sort_order)
                SELECT :id, :project, :name, :description, :status, COALESCE(MAX(sort_order), 0) + 1 FROM milestone WHERE project_id = :project
                """).param("id", id).param("project", project).param("name", name)
                .param("description", description).param("status", status).update();
    }

    private static void insertCriterion(Scenario s, String id) {
        s.ctx().jdbc().sql("""
                INSERT INTO milestone_criterion (id, id_key, project_id, code, criterion_text, state, version,
                                                 created_by, milestone_id)
                VALUES (:id, :idKey, :project, :code, 'carried gate', 'UNKNOWN', 1, 'claude:legacy', :milestoneId)
                """).param("id", id).param("idKey", id.toUpperCase(Locale.ROOT)).param("project", s.projectId())
                .param("code", "GATE-A").param("milestoneId", "ms-ws-lead").update();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8856")
    @Test
    @DisplayName("carried-over names that the name rule cannot address get deterministic unique names, criteria follow, the old names are audited, and the milestones are managed by name afterwards")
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
        insertMilestone(s, "ms-nfd", "re\u0301sume\u0301", null, "ACTIVE");
        insertMilestone(s, "ms-trail", "1.0 ", null, "CLOSED");
        insertMilestone(s, "ms-quote", " a\" new_name=\"b", null, "ACTIVE");
        insertMilestone(s, "ms-ws-lead", " 1.0", null, "ACTIVE");
        String carried = s.criterionId("carried");
        insertCriterion(s, carried);
        // before the repair a lookup by the normalized name reaches another milestone than the carried one
        assertThat(milestones.find(project, TextRule.MILESTONE_NAME.required(" 1.0")).orElseThrow().id()).isEqualTo(current);

        List<Renamed> renamed = s.bean(MilestoneNameRepairService.class).repair(TestOwners.OWNER);

        String cutLong = "L".repeat(96) + " (2)";
        // the repair covers every project of the database; the renames of this one, in the order of the ids
        assertThat(renamed).filteredOn(rename -> Objects.equals(rename.projectId(), project)).containsExactly(
                new Renamed(project, "ms-blank", "   ", "milestone"),
                new Renamed(project, "ms-ideo", "2.0　", "2.0"),
                new Renamed(project, "ms-long", LONG, cutLong),
                new Renamed(project, "ms-nfd", "re\u0301sume\u0301", "résumé"),
                new Renamed(project, "ms-quote", " a\" new_name=\"b", "a\" new_name=\"b"),
                new Renamed(project, "ms-trail", "1.0 ", "1.0 (2)"),
                new Renamed(project, "ms-ws-lead", " 1.0", "1.0 (3)"));
        List<MilestoneRepository.Entry> all = milestones.list(List.of(project), true);
        assertThat(all).hasSize(9).allSatisfy(row -> assertThat(TextRule.MILESTONE_NAME.isNormalized(row.name()))
                .as(row.id()).isTrue());
        Set<String> names = new HashSet<>();
        all.forEach(row -> assertThat(names.add(row.name())).as("unique " + row.name()).isTrue());
        assertThat(milestones.findById(project, "ms-blank").orElseThrow().status()).isEqualTo(MilestoneStatus.ARCHIVED);
        assertThat(milestones.findById(project, "ms-trail").orElseThrow().status()).isEqualTo(MilestoneStatus.CLOSED);
        assertThat(milestones.findById(project, "ms-long").orElseThrow().description()).isEqualTo("legacy version");
        assertThat(milestones.find(project, "1.0").orElseThrow().id()).isEqualTo(current);
        assertThat(s.criterionMilestone(carried)).isEqualTo("1.0 (3)");

        List<OwnerAuditEntry> audit = s.bean(OwnerAuditRepository.class).findBySubjectOrderById(project).stream()
                .filter(row -> row.operation() == OwnerAction.MILESTONE_RENAMED).toList();
        assertThat(audit).hasSize(7).allSatisfy(row -> assertThat(row.actor()).isEqualTo(TestOwners.OWNER.value()));
        assertThat(audit).extracting(OwnerAuditEntry::detail).contains(
                "milestone_id=ms-ws-lead old_name=\" 1.0\" new_name=\"1.0 (3)\"",
                "milestone_id=ms-long old_name=\"" + LONG + "\" new_name=\"" + cutLong + "\"",
                "milestone_id=ms-quote old_name=\" a\\\" new_name=\\\"b\" new_name=\"a\\\" new_name=\\\"b\"");

        // every carried milestone is now reached by its name: filtered, renamed, given a criterion
        assertThat(s.bean(ListService.class).criteria(new CriteriaQuery(project, null, "1.0 (3)", 50, null)).items())
                .extracting(ListService.CriterionItem::id).containsExactly(carried);
        service.update(project, s.readMilestone(project, "ms-ws-lead"), "1.0-legacy", null);
        assertThat(milestones.findById(project, "ms-ws-lead").orElseThrow().name()).isEqualTo("1.0-legacy");
        assertThat(s.criterionMilestone(carried)).isEqualTo("1.0-legacy");
        assertThat(s.criterionMilestone(s.newCriterion("long", cutLong, "GATE-L").id())).isEqualTo(cutLong);
        assertThat(milestones.find(project, "2.0").orElseThrow().id()).isEqualTo("ms-ideo");

        // a second run finds nothing to do and writes nothing
        assertThat(s.bean(MilestoneNameRepairService.class).repair(TestOwners.OWNER)).isEmpty();
        assertThat(s.bean(OwnerAuditRepository.class).findBySubjectOrderById(project).stream()
                .filter(row -> row.operation() == OwnerAction.MILESTONE_RENAMED)).hasSize(7);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8857")
    @Test
    @DisplayName("the name is put in NFC, stripped and cut by code points, blank becomes the fallback, and the lowest free suffix keeps it unique within the limit")
    void namesAreNormalisedByTheRule() {
        assertThat(MilestoneNameRepairService.normalized(" \t ")).isEqualTo("milestone");
        assertThat(MilestoneNameRepairService.normalized(" 1.0\n")).isEqualTo("1.0");
        String astral = "🚀".repeat(101);
        String cut = MilestoneNameRepairService.normalized(astral);
        assertThat(cut.codePointCount(0, cut.length())).isEqualTo(100);
        assertThat(cut).isEqualTo("🚀".repeat(100));
        assertThat(MilestoneNameRepairService.normalized("A".repeat(99) + " B")).isEqualTo("A".repeat(99));
        String decomposed = MilestoneNameRepairService.normalized("e\u0301".repeat(100));
        assertThat(decomposed).as("counted as it is stored, in NFC").isEqualTo("é".repeat(100));
        assertThat(TextRule.MILESTONE_NAME.isNormalized(decomposed)).isTrue();
        assertThat(MilestoneNameRepairService.uniqueName("v", Set.of())).isEqualTo("v");
        assertThat(MilestoneNameRepairService.uniqueName("v", Set.of("v", "v (2)"))).isEqualTo("v (3)");
        String hundred = "x".repeat(100);
        String unique = MilestoneNameRepairService.uniqueName(hundred, Set.of(hundred));
        assertThat(unique).isEqualTo("x".repeat(96) + " (2)");
        assertThat(TextRule.MILESTONE_NAME.isNormalized(unique)).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8858")
    @Test
    @DisplayName("the repair of two projects and an owner command that pins the second project and then takes the counter of the audit trail both complete: the repair pins every project before it takes the counter, so the two never wait for each other")
    void repairTakesTheLocksInTheOrderOfTheOwnerCommands(Scenario s)
            throws InterruptedException, ExecutionException, TimeoutException {
        List<String> projects = Stream.of(s.otherProject(), s.otherProject()).sorted().toList();
        String first = projects.get(0);
        String second = projects.get(1);
        String suffix = Scenario.uuid().substring(0, 8);
        insertMilestone(s, first, "ms-first-" + suffix, " 1.0", null, "ACTIVE");
        insertMilestone(s, second, "ms-second-" + suffix, " 2.0", null, "ACTIVE");
        MilestoneService service = s.bean(MilestoneService.class);
        service.add(second, "3.0", null);
        String closing = s.bean(MilestoneRepository.class).find(second, "3.0").orElseThrow().id();

        // the owner command: pins the second project, holds it until the repair waits for it, then changes a status, which
        // takes the counter of the audit trail; the order of every owner command (project, then counter)
        CountDownLatch pinned = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        AtomicInteger holder = new AtomicInteger();
        Future<MilestoneService.BulkStatusResult> command = Parallel.start(() -> s.ctx().tx(() -> {
            s.bean(ProjectPinner.class).pin(ProjectId.of(second));
            holder.set(LockWaits.backendPid(s.ctx().jdbc()));
            pinned.countDown();
            try {
                if (!proceed.await(60, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("the owner command was not let go on");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
            return service.changeStatuses(second, List.of(s.readMilestone(second, closing)), MilestoneStatus.CLOSED, true, TestOwners.OWNER);
        }));
        assertThat(pinned.await(60, TimeUnit.SECONDS)).isTrue();

        Future<List<Renamed>> repair = Parallel.start(() -> s.bean(MilestoneNameRepairService.class).repair(TestOwners.OWNER));
        // the repair has reached the second project and waits for its lock
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder.get());
        proceed.countDown();

        // a repair that held the counter while it waited would deadlock here and one of the two would be aborted
        assertThat(command.get(60, TimeUnit.SECONDS).changed()).containsExactly("3.0");
        assertThat(repair.get(60, TimeUnit.SECONDS)).contains(
                new Renamed(first, "ms-first-" + suffix, " 1.0", "1.0"),
                new Renamed(second, "ms-second-" + suffix, " 2.0", "2.0"));
        OwnerAuditRepository audit = s.bean(OwnerAuditRepository.class);
        assertThat(audit.findBySubjectOrderById(first)).extracting(OwnerAuditEntry::operation)
                .containsOnlyOnce(OwnerAction.MILESTONE_RENAMED);
        assertThat(audit.findBySubjectOrderById(second)).extracting(OwnerAuditEntry::operation)
                .contains(OwnerAction.MILESTONE_RENAMED, OwnerAction.MILESTONE_CLOSED);
    }
}
