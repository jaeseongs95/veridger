// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.driver.DriverLoader;
import org.veridger.database.driver.DriverRegistration;
import org.veridger.database.driver.LedgerJdbcProperties;
import org.veridger.database.repository.CriterionRepository;
import org.veridger.database.repository.CriterionVersionBackupRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.testing.database.PostgresDriver;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestDriverRegistration;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.CriterionVersionLinkService.Entry;
import org.veridger.application.admin.CriterionVersionLinkService.Link;
import org.veridger.application.admin.CriterionVersionLinkService.Match;
import org.veridger.application.admin.CriterionVersionLinkService.Result;
import org.veridger.application.admin.CriterionVersionLinkService.Status;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.read.DetailService;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.CriterionVersionArchiveRepository;
import org.veridger.database.repository.CriterionVersionArchiveRepository.Archived;
import org.veridger.database.repository.CriterionVersionArchiveRepository.SourceKind;
import org.veridger.database.repository.OwnerAuditRepository;
import org.veridger.domain.model.OwnerAuditEntry;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.ProjectId;
import org.veridger.testing.TestOwners;
import org.veridger.testing.database.LockWaits;

/**
 * CVL-10 .. CVL-15: the owner's restore of the 12.x links of a release criterion to another version into their read-only
 * archive, and the record of the links given up, on the PostgreSQL of the test PC: the links of the history (the rows of the
 * upgrade decision and the 12.x rows), the milestone each link is matched to, the rows and audit rows a run writes, a second run
 * that writes nothing, a run that waits for a project another owner command holds, and the archived links on the criterion
 * detail.
 */
@LedgerServiceTest
class CriterionVersionLinkServiceTest {

    private static final Instant T0 = Instant.parse("2026-12-07T09:00:00Z");

    private static void milestone(Scenario s, String project, String id, String name) {
        s.ctx().jdbc().sql("""
                INSERT INTO milestone (id, project_id, name, description, status, sort_order)
                SELECT :id, :project, :name, NULL, 'ACTIVE', COALESCE(MAX(sort_order), 0) + 1 FROM milestone
                WHERE project_id = :project
                """).param("id", id).param("project", project).param("name", name).update();
    }

    private static void criterion(Scenario s, String project, String id, String milestoneId) {
        s.ctx().jdbc().sql("INSERT INTO milestone_criterion (id, id_key, project_id, code, criterion_text, state, version, "
                + "created_by, milestone_id) VALUES (:id, :id, :project, :code, 'gate', 'UNKNOWN', 1, 'claude:old', :ms)")
                .param("id", id).param("project", project).param("code", "G-" + id).param("ms", milestoneId).update();
    }

    /** A history row as an earlier release wrote it (SQL, not a service); the counter moves past its id as the import does. */
    private static long history(Scenario s, String project, String criterion, String op, String changes) {
        long id = s.count("SELECT issued_no FROM id_counter WHERE name = 'HISTORY'") + 1;
        s.ctx().jdbc().sql("INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, "
                + "changes, reason, operation_key, project_id) VALUES (?, ?, 'user:owner', 'ledger_admin', 'DECLARED', "
                + "'CRITERION', ?, ?, ?, 'link of a 12.x criterion to a version', ?, ?)")
                .param(id).param(Timestamp.from(T0)).param(criterion).param(op).param(changes).param(Scenario.uuid())
                .param(project).update();
        s.ctx().jdbc().sql("UPDATE id_counter SET issued_no = issued_no + 1 WHERE name = 'HISTORY'").update();
        return id;
    }

    private static String linked(String name) {
        return "{\"project_version\":[null,\"" + name + "\"]}";
    }

    private static String unlinked(String name) {
        return "{\"project_version\":[\"" + name + "\",null]}";
    }

    private static CriterionVersionLinkService service(Scenario s) {
        return s.bean(CriterionVersionLinkService.class);
    }

    @Test
    @DisplayName("CVL-10: the history holds, per criterion and version name, the last LINK row unless a later UNLINK row undid it: a 12.x row is HISTORY (no version id), a row of the upgrade decision keep is HISTORY_KEEP with its version id (a LINK row of another decision is HISTORY with it), a discard row of the upgrade undoes the 12.x link; rows whose changes are no JSON, name no version, an empty name or no project are not links; a project filter reads only that project")
    void theHistoryHoldsTheLinksThatWereNotUndone(Scenario s) {
        String p = s.projectId();
        String q = s.otherProject();
        String c1 = s.criterionId("h1");
        String c2 = s.criterionId("h2");
        String c3 = s.criterionId("h3");
        long twoZero = history(s, p, c1, "LINK", linked("2.0"));
        history(s, p, c1, "LINK", linked("3.0"));
        history(s, p, c1, "UNLINK", unlinked("3.0"));
        long kept = history(s, p, c2, "LINK", "{\"project_version\":[null,\"2.0\"],\"project_version_id\":[null,\"ID-2\"],"
                + "\"criterion_version_link\":[null,\"keep\"]}");
        history(s, p, c3, "LINK", linked("2.0"));
        history(s, p, c3, "UNLINK", "{\"project_version\":[\"2.0\",null],\"project_version_id\":[\"ID-2\",null],"
                + "\"criterion_version_link\":[null,\"discard\"]}");
        String c4 = s.criterionId("h4");
        long notKept = history(s, p, c4, "LINK", "{\"project_version\":[null,\"4.0\"],\"project_version_id\":[null,"
                + "\"ID-4\"],\"criterion_version_link\":[null,\"discard\"]}");
        history(s, p, c1, "LINK", "not json");
        history(s, p, c1, "LINK", "{\"milestone\":[null,\"x\"]}");
        history(s, p, c1, "LINK", linked(""));
        history(s, p, c1, "LINK", "{\"project_version\":[null,null]}");
        history(s, null, c1, "LINK", linked("7.0"));
        long own = history(s, p, c1, "LINK", linked("1.0"));
        long other = history(s, q, "Q-C-1", "LINK", linked("5.0"));

        List<Link> links = service(s).historyLinks(p);

        assertThat(links).containsExactly(
                new Link(p, c1, null, "1.0", SourceKind.HISTORY, own),
                new Link(p, c1, null, "2.0", SourceKind.HISTORY, twoZero),
                new Link(p, c2, "ID-2", "2.0", SourceKind.HISTORY_KEEP, kept),
                new Link(p, c4, "ID-4", "4.0", SourceKind.HISTORY, notKept));
        assertThat(service(s).historyLinks(null)).filteredOn(link -> List.of(p, q).contains(link.projectId()))
                .containsExactly(links.get(0), links.get(1), links.get(2), links.get(3),
                        new Link(q, "Q-C-1", null, "5.0", SourceKind.HISTORY, other));
    }

    @Test
    @DisplayName("CVL-11: each link is matched to the milestone of the same id and name, else of the same name, else of the same id (renamed since); a link of no such milestone is NO_MATCH, of a criterion not in the ledger NO_CRITERION, of the criterion's own milestone OWN_MILESTONE, of an archived link RESTORED, the rest RESTORABLE; a recorded discard is shown and changes nothing of the status; the plan writes nothing")
    void eachLinkIsMatchedToTheMilestoneItsVersionBecame(Scenario s) {
        String p = s.projectId();
        String u = Scenario.uuid().substring(0, 8);
        milestone(s, p, "m1-" + u, "1.0");
        milestone(s, p, "m2-" + u, "2.0.0");
        milestone(s, p, "m15-" + u, "1.5");
        milestone(s, p, "m3-" + u, "3.0");
        milestone(s, p, "m3rc-" + u, "3.0-rc");
        String c = s.criterionId("m");
        criterion(s, p, c, "m1-" + u);
        List<Link> links = List.of(
                new Link(p, c, "m2-" + u, "2.0", SourceKind.BACKUP, null),
                new Link(p, c, "gone-" + u, "1.5", SourceKind.BACKUP, null),
                new Link(p, c, "m3-" + u, "3.0", SourceKind.BACKUP, null),
                new Link(p, c, "m3-" + u, "3.0-rc", SourceKind.BACKUP, null),
                new Link(p, c, null, "9.9", SourceKind.HISTORY, 1L),
                new Link(p, c, null, "1.0", SourceKind.HISTORY, 2L),
                new Link(p, s.criterionId("absent"), null, "1.5", SourceKind.HISTORY, 3L),
                new Link(p, "not a valid id \u0001", null, "1.5", SourceKind.HISTORY, 4L));
        // the link of 9.9 was given up before, through the product's own path
        service(s).discard(List.of(links.get(4)), TestOwners.OWNER);
        long auditBefore = s.count("SELECT COUNT(*) FROM owner_audit");

        List<Entry> plan = service(s).plan(links);

        assertThat(plan).containsExactly(
                new Entry(links.get(0), "m2-" + u, "2.0.0", Match.ID, Status.RESTORABLE, false),
                new Entry(links.get(1), "m15-" + u, "1.5", Match.NAME, Status.RESTORABLE, false),
                new Entry(links.get(2), "m3-" + u, "3.0", Match.ID, Status.RESTORABLE, false),
                new Entry(links.get(3), "m3rc-" + u, "3.0-rc", Match.NAME, Status.RESTORABLE, false),
                new Entry(links.get(4), null, null, Match.NONE, Status.NO_MATCH, true),
                new Entry(links.get(5), "m1-" + u, "1.0", Match.NAME, Status.OWN_MILESTONE, false),
                new Entry(links.get(6), null, null, Match.NONE, Status.NO_CRITERION, false),
                new Entry(links.get(7), null, null, Match.NONE, Status.NO_CRITERION, false));
        assertThat(plan).extracting(Entry::restorable).containsExactly(true, true, true, true, false, false, false, false);
        assertThat(plan).extracting(Entry::discardable).containsExactly(true, true, true, true, false, false, true, true);
        assertThat(s.count("SELECT COUNT(*) FROM owner_audit")).isEqualTo(auditBefore);
        assertThat(s.count("SELECT COUNT(*) FROM criterion_version_link WHERE criterion_id = ?", c)).isZero();
    }

    @Test
    @DisplayName("CVL-12: restore writes one archive row per RESTORABLE link with the original values, its milestone, source, history row, time and owner, and one CRIT_LINK_RESTORED audit row each (subject criterion|version name); the other links get nothing; a link given up before is restored; a second run writes nothing and reports the links as RESTORED")
    void restoreWritesEachRestorableLinkOnceAndAuditsIt(Scenario s) {
        String p = s.projectId();
        String u = Scenario.uuid().substring(0, 8);
        milestone(s, p, "m1-" + u, "1.0");
        milestone(s, p, "m2-" + u, "2.0");
        String c = s.criterionId("r");
        criterion(s, p, c, "m1-" + u);
        Link backup = new Link(p, c, "m2-" + u, "2.0", SourceKind.BACKUP, null);
        Link kept = new Link(p, c, null, "2.0-rc", SourceKind.HISTORY_KEEP, 77L);
        Link none = new Link(p, c, null, "9.9", SourceKind.HISTORY, 78L);
        Link own = new Link(p, c, null, "1.0", SourceKind.HISTORY, 79L);
        milestone(s, p, "m2rc-" + u, "2.0-rc");
        service(s).discard(List.of(kept), TestOwners.OWNER);
        Instant now = s.ctx().clock().instant();

        Result first = service(s).restore(List.of(backup, kept, none, own), TestOwners.OWNER);

        assertThat(first.written()).isEqualTo(2);
        assertThat(first.entries()).extracting(Entry::status)
                .containsExactly(Status.RESTORABLE, Status.RESTORABLE, Status.NO_MATCH, Status.OWN_MILESTONE);
        assertThat(first.entries().get(1).discarded()).isTrue();
        CriterionVersionArchiveRepository archive = s.bean(CriterionVersionArchiveRepository.class);
        assertThat(archive.archived(p)).containsExactly(
                new Archived(p, c, "2.0", "m2-" + u, "m2-" + u, SourceKind.BACKUP, null, now, "test:owner"),
                new Archived(p, c, "2.0-rc", null, "m2rc-" + u, SourceKind.HISTORY_KEEP, 77L, now, "test:owner"));
        OwnerAuditRepository audit = s.bean(OwnerAuditRepository.class);
        assertThat(audit.findBySubjectOrderById(c + "|2.0")).singleElement().satisfies(row -> {
            assertThat(row.operation()).isEqualTo(OwnerAction.CRIT_LINK_RESTORED);
            assertThat(row.actor()).isEqualTo("test:owner");
            assertThat(row.detail()).isEqualTo("project=" + p + " version_name=\"2.0\" version_id=m2-" + u
                    + " milestone_id=m2-" + u + " source=BACKUP history_id=none");
        });
        assertThat(audit.findBySubjectOrderById(c + "|2.0-rc")).extracting(OwnerAuditEntry::operation)
                .containsExactly(OwnerAction.CRIT_LINK_DISCARDED, OwnerAction.CRIT_LINK_RESTORED);
        assertThat(audit.findBySubjectOrderById(c + "|2.0-rc").get(1).detail()).isEqualTo("project=" + p
                + " version_name=\"2.0-rc\" version_id=none milestone_id=m2rc-" + u + " source=HISTORY_KEEP history_id=77");
        assertThat(audit.findBySubjectOrderById(c + "|9.9")).isEmpty();
        assertThat(audit.findBySubjectOrderById(c + "|1.0")).isEmpty();
        long auditRows = s.count("SELECT COUNT(*) FROM owner_audit");

        Result again = service(s).restore(List.of(backup, kept, none, own), TestOwners.OWNER);

        assertThat(again.written()).isZero();
        assertThat(again.entries()).extracting(Entry::status)
                .containsExactly(Status.RESTORED, Status.RESTORED, Status.NO_MATCH, Status.OWN_MILESTONE);
        assertThat(archive.archived(p)).hasSize(2);
        assertThat(s.count("SELECT COUNT(*) FROM owner_audit")).isEqualTo(auditRows);
    }

    @Test
    @DisplayName("CVL-13: discard writes one CRIT_LINK_DISCARDED audit row per link that is restorable, of no milestone or of no criterion and not given up yet (detail with the values of the link), nothing for a restored link or the criterion's own milestone, and changes no archive row; a second run writes nothing")
    void discardRecordsEachLinkOnceAndChangesNothingElse(Scenario s) {
        String p = s.projectId();
        String u = Scenario.uuid().substring(0, 8);
        milestone(s, p, "m1-" + u, "1.0");
        milestone(s, p, "m2-" + u, "2.0");
        milestone(s, p, "m3-" + u, "3.0");
        String c = s.criterionId("d");
        criterion(s, p, c, "m1-" + u);
        Link restored = new Link(p, c, "m3-" + u, "3.0", SourceKind.BACKUP, null);
        service(s).restore(List.of(restored), TestOwners.OWNER);
        Link open = new Link(p, c, "m2-" + u, "2.0", SourceKind.BACKUP, null);
        Link none = new Link(p, c, null, "9.9", SourceKind.HISTORY, 5L);
        Link absent = new Link(p, s.criterionId("absent"), null, "2.0", SourceKind.HISTORY, 6L);
        Link own = new Link(p, c, "m1-" + u, "1.0", SourceKind.BACKUP, null);
        List<Archived> archiveBefore = s.bean(CriterionVersionArchiveRepository.class).archived(p);

        Result first = service(s).discard(List.of(restored, open, none, absent, own), TestOwners.OWNER);

        assertThat(first.written()).isEqualTo(3);
        OwnerAuditRepository audit = s.bean(OwnerAuditRepository.class);
        assertThat(audit.findBySubjectOrderById(c + "|2.0")).singleElement().satisfies(row -> {
            assertThat(row.operation()).isEqualTo(OwnerAction.CRIT_LINK_DISCARDED);
            assertThat(row.detail()).isEqualTo("project=" + p + " version_name=\"2.0\" version_id=m2-" + u
                    + " milestone_id=m2-" + u + " source=BACKUP history_id=none");
        });
        assertThat(audit.findBySubjectOrderById(c + "|9.9")).extracting(OwnerAuditEntry::detail).containsExactly(
                "project=" + p + " version_name=\"9.9\" version_id=none milestone_id=none source=HISTORY history_id=5");
        assertThat(audit.findBySubjectOrderById(s.criterionId("absent") + "|2.0")).hasSize(1);
        assertThat(audit.findBySubjectOrderById(c + "|3.0")).extracting(OwnerAuditEntry::operation)
                .containsExactly(OwnerAction.CRIT_LINK_RESTORED);
        assertThat(audit.findBySubjectOrderById(c + "|1.0")).isEmpty();
        assertThat(s.bean(CriterionVersionArchiveRepository.class).archived(p)).isEqualTo(archiveBefore);
        long auditRows = s.count("SELECT COUNT(*) FROM owner_audit");

        Result again = service(s).discard(List.of(restored, open, none, absent, own), TestOwners.OWNER);

        assertThat(again.written()).isZero();
        assertThat(again.entries()).extracting(Entry::discarded).containsExactly(false, true, true, true, false);
        assertThat(s.count("SELECT COUNT(*) FROM owner_audit")).isEqualTo(auditRows);
    }

    @Test
    @DisplayName("CVL-14: a restore waits for a project that another owner command holds and matches the links again under the pin: the link that command archived meanwhile is RESTORED and not inserted again (no duplicate key), the other link is restored")
    void restoreMatchesTheLinksAgainUnderThePin(Scenario s)
            throws InterruptedException, ExecutionException, TimeoutException {
        String p = s.projectId();
        String u = Scenario.uuid().substring(0, 8);
        milestone(s, p, "m1-" + u, "1.0");
        milestone(s, p, "m2-" + u, "2.0");
        milestone(s, p, "m3-" + u, "3.0");
        String c = s.criterionId("w");
        criterion(s, p, c, "m1-" + u);
        Link first = new Link(p, c, "m2-" + u, "2.0", SourceKind.BACKUP, null);
        Link second = new Link(p, c, "m3-" + u, "3.0", SourceKind.BACKUP, null);
        CountDownLatch pinned = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        AtomicInteger holder = new AtomicInteger();
        Future<Object> other = Parallel.start(() -> s.ctx().tx(() -> {
            s.bean(ProjectPinner.class).pin(ProjectId.of(p));
            holder.set(LockWaits.backendPid(s.ctx().jdbc()));
            pinned.countDown();
            try {
                if (!proceed.await(60, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("the other command was not let go on");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
            s.bean(CriterionVersionArchiveRepository.class).insert(new Archived(p, c, "2.0", "m2-" + u, "m2-" + u,
                    SourceKind.BACKUP, null, T0, "cli:other"));
            return null;
        }));
        assertThat(pinned.await(60, TimeUnit.SECONDS)).isTrue();

        Future<Result> restore = Parallel.start(() -> service(s).restore(List.of(first, second), TestOwners.OWNER));
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder.get());
        proceed.countDown();
        other.get(60, TimeUnit.SECONDS);

        Result result = restore.get(60, TimeUnit.SECONDS);
        assertThat(result.written()).isEqualTo(1);
        assertThat(result.entries()).extracting(Entry::status).containsExactly(Status.RESTORED, Status.RESTORABLE);
        assertThat(s.bean(CriterionVersionArchiveRepository.class).archived(p)).extracting(Archived::restoredBy)
                .containsExactly("cli:other", "test:owner");
    }

    @Test
    @DisplayName("CVL-15: the criterion detail lists its archived links in the order of their version names with the version name and id as they were, the milestone id and its current name, the source and the time; a criterion without any has an empty list")
    void theDetailShowsTheArchivedLinks(Scenario s) {
        String p = s.projectId();
        String u = Scenario.uuid().substring(0, 8);
        milestone(s, p, "m1-" + u, "1.0");
        milestone(s, p, "m2-" + u, "2.0");
        String c = s.criterionId("v");
        criterion(s, p, c, "m1-" + u);
        String plain = s.criterionId("plain");
        criterion(s, p, plain, "m1-" + u);
        CriterionVersionArchiveRepository archive = s.bean(CriterionVersionArchiveRepository.class);
        s.ctx().tx(() -> {
            archive.insert(new Archived(p, c, "2.0-rc", null, "m2-" + u, SourceKind.HISTORY, 9L, T0, "cli:alice"));
            archive.insert(new Archived(p, c, "2.0", "m2-" + u, "m2-" + u, SourceKind.BACKUP, null, T0, "cli:alice"));
            return null;
        });
        s.ctx().jdbc().sql("UPDATE milestone SET name = '2.0.0' WHERE id = :id").param("id", "m2-" + u).update();

        DetailService details = s.bean(DetailService.class);

        assertThat(details.criterion(c).archivedVersionLinks()).containsExactly(
                new DetailService.ArchivedVersionLink("2.0", "m2-" + u, "m2-" + u, "2.0.0", "BACKUP", T0),
                new DetailService.ArchivedVersionLink("2.0-rc", null, "m2-" + u, "2.0.0", "HISTORY", T0));
        assertThat(details.criterion(c).milestone()).isEqualTo("1.0");
        assertThat(details.criterion(plain).archivedVersionLinks()).isEmpty();
    }

    @TempDir
    Path temp;

    @Test
    @DisplayName("CVL-16: the links of a copy of a 12.x database are read over the registered driver as BACKUP links with their version id and name, in the order of project, criterion and name, with the schema version of the copy")
    void theLinksOfACopyAreBackupLinks(Scenario s) throws IOException {
        Path files = Files.createDirectories(temp.resolve("v31"));
        for (MigrationFile file : MigrationFile.load(new PathMatchingResourcePatternResolver(),
                SchemaProperties.DEFAULT_LOCATION)) {
            if (file.version() <= 31) {
                Files.writeString(files.resolve(file.fileName()), file.text(), StandardCharsets.UTF_8);
            }
        }
        Map<String, Object> driver = TestDriverRegistration.settings();
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("loader", new DriverLoader());
        beans.addBean("jdbc", new LedgerJdbcProperties("jdbc:postgresql://unused", "unused", null, 1,
                new DriverRegistration(Path.of((String) driver.get("ledger.jdbc.driver.jar")), PostgresDriver.CLASS_NAME,
                        (String) driver.get("ledger.jdbc.driver.sha256"), null)));
        CriterionVersionLinkService service = new CriterionVersionLinkService(
                s.bean(CriterionVersionArchiveRepository.class),
                new CriterionVersionBackupRepository(beans.getBeanProvider(DriverLoader.class),
                        beans.getBeanProvider(LedgerJdbcProperties.class)),
                s.bean(CriterionRepository.class), s.bean(MilestoneRepository.class), s.bean(ProjectPinner.class),
                s.bean(OwnerAuditWriter.class), s.bean(LedgerJson.class), s.bean(TestClock.class));
        TestDatabase database = TestDatabase.shared();
        try (TestSchema copy = database.newSchema()) {
            TestSchemaServices.migrator(copy.dataSource(), new SchemaProperties(files.toUri().toString(), true, null),
                    Clock.fixed(T0, ZoneOffset.UTC)).migrate();
            JdbcClient jdbc = JdbcClient.create(copy.dataSource());
            jdbc.sql("INSERT INTO project (id, code, title, display_name, next_issue_no, version, created_by) VALUES "
                    + "('b1', 'B1', 'b1', 'b1', 0, 1, 'user:owner')").update();
            jdbc.sql("INSERT INTO project_version (project_id, id, name) VALUES ('b1', 'v-1', '1.0'), ('b1', 'v-2', '2.0'), "
                    + "('b1', 'v-2', '2.0-rc')").update();
            jdbc.sql("INSERT INTO milestone_criterion (id, id_key, project_id, milestone_name, code, criterion_text, state, "
                    + "version, created_by) VALUES ('B1-C-1', 'B1-C-1', 'b1', '1.0', 'G1', 'gate', 'UNKNOWN', 1, 'claude:a')")
                    .update();
            jdbc.sql("INSERT INTO project_version_item (project_id, version_id, item_kind, item_id) VALUES "
                    + "('b1', 'v-2', 'criterion', 'B1-C-1')").update();

            CriterionVersionLinkService.BackupLinks read = service.backupLinks(new CriterionVersionBackupRepository.Access(
                    database.settings().url(), database.settings().user(),
                    database.settings().ownerPassword().orElseThrow().toCharArray(), copy.name()), null);

            assertThat(read.schemaVersion()).isEqualTo(31);
            assertThat(read.beforeUpgrade()).isTrue();
            assertThat(read.links()).containsExactly(new Link("b1", "B1-C-1", "v-2", "2.0", SourceKind.BACKUP, null),
                    new Link("b1", "B1-C-1", "v-2", "2.0-rc", SourceKind.BACKUP, null));
        }
    }

    @Test
    @DisplayName("CVL-17: a restored link whose milestone was renamed since is still RESTORED and is not matched again")
    void aRestoredLinkStaysRestored(Scenario s) {
        String p = s.projectId();
        String u = Scenario.uuid().substring(0, 8);
        milestone(s, p, "own-" + u, "1.0");
        milestone(s, p, "four-" + u, "4.0");
        String c = s.criterionId("r");
        criterion(s, p, c, "own-" + u);
        Link byName = new Link(p, c, null, "4.0", SourceKind.HISTORY, 1L);
        service(s).restore(List.of(byName), TestOwners.OWNER);
        s.ctx().jdbc().sql("UPDATE milestone SET name = '4.0.0' WHERE project_id = :p AND id = :id")
                .param("p", p).param("id", "four-" + u).update();

        assertThat(service(s).plan(List.of(byName))).containsExactly(
                new Entry(byName, null, null, Match.NONE, Status.RESTORED, false));
    }
}
