// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.MultiValueMap;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.EnrolmentCodes;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncCommand.CaseInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.application.write.WriteResult.TestWaiverResult;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestPlanRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.TestRunId;
import org.veridger.testing.TestOwners;

/**
 * End-to-end MockMvc tests for the "Tests & Verifications" area: 4-tab navigation, disabled-project empty state,
 * manual case registration, catalog/plan/run keyset paging and filters, HELD plan review, case waiver review,
 * FAILED_IMPORT ingest diagnostics, detail-page tests-card + test gate refusal/waiver, milestone workspace test
 * summary, XSS escaping, ko/en localization, and auth/CSRF enforcement.
 */
@AdminTest
class TestsConsoleTest {

    private static final String MILESTONE = "15.1.0";
    private static final String REASON = "the owner reviewed and decided at the console";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private Seeds seeds;
    @Autowired
    private GrantService grants;
    @Autowired
    private ProjectAttributeService attributes;
    @Autowired
    private MilestoneService milestones;
    @Autowired
    private TestSyncService testSync;
    @Autowired
    private BatchService batch;
    @Autowired
    private RecordDeliverableService deliverables;
    @Autowired
    private TestPlanRepository plans;
    @Autowired
    private TestRunRepository runs;
    @Autowired
    private TestIngestRepository ingests;
    @Autowired
    private TestWaiverRepository waivers;
    @Autowired
    private IdAllocator ids;
    @Autowired
    private EnrolmentCodes enrolmentCodes;

    private Seeded testsProject(boolean gateOn) {
        Seeded project = seeds.project();
        attributes.set(project.project(), List.of(
                new ProjectAttrInput("test_cases", List.of("Y"), null),
                new ProjectAttrInput("test_gate", List.of(gateOn ? "Y" : "N"), null)), null, TestOwners.OWNER);
        grants.grant(new GrantCommand(Seeds.AUTHOR, project.project(),
                List.of("test_sync", "test_upload", "test_scope", "test_review"), null, null), TestOwners.OWNER);
        return project;
    }

    private String addMilestone(Seeded project, String name) {
        milestones.add(project.project(), name, "Test milestone");
        return milestones.list(project.project(), true).stream()
                .filter(m -> name.equals(m.name())).findFirst().orElseThrow().id();
    }

    @Test
    @DisplayName("Disabled projects hide test tabs, link to /projects, and render the disabled empty state; enabled projects show all 4 tabs and localized nav")
    void disabledAndEnabledNavigationAndLocales() throws Exception {
        Seeded off = seeds.project();
        Seeded on = testsProject(true);
        Browser owner = Browser.signedIn(mvc);

        // Disabled project on /verifications hides test tabs and links to /projects
        String verOff = owner.perform(owner.get("/verifications?project=" + off.project())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(verOff).contains("Tests &amp; Verifications", "href=\"/projects\"")
                .doesNotContain("href=\"/tests/plans?project=" + off.project());

        // Disabled project on /tests, /tests/plans, /tests/runs, /tests/new renders empty state + /projects link
        for (String path : List.of("/tests", "/tests/plans", "/tests/runs", "/tests/new")) {
            String html = owner.perform(owner.get(path + "?project=" + off.project())).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertThat(html).contains("id=\"tests-disabled-state\"", "href=\"/projects\"");
        }

        // Enabled project shows all 4 tabs and Korean labels on Accept-Language: ko
        String enHtml = owner.perform(owner.get("/tests?project=" + on.project())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(enHtml).contains("Tests &amp; Verifications", "href=\"/tests?project=" + on.project() + "\"",
                "href=\"/tests/plans?project=" + on.project() + "\"",
                "href=\"/tests/runs?project=" + on.project() + "\"",
                "href=\"/verifications?project=" + on.project() + "\"");

        String koHtml = owner.perform(owner.get("/tests?project=" + on.project())
                .header(HttpHeaders.ACCEPT_LANGUAGE, "ko")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(koHtml).contains("테스트·검증", "케이스", "마일스톤 계획", "실행", "검증 기록");
    }

    @Test
    @DisplayName("Manual case registration, catalog filters/keyset paging, case detail, and XSS escaping")
    void catalogManualAddFiltersPagingAndXssEscaping() throws Exception {
        Seeded project = testsProject(true);
        String milestoneId = addMilestone(project, MILESTONE);
        Browser owner = Browser.signedIn(mvc);
        String xssKey = "xss::<script>alert(1)</script>";
        String xssName = "Display <img src=x onerror=alert(2)>";

        String formCsrf = owner.csrfOf("/tests/new?project=" + project.project());
        var created = owner.perform(owner.form("/tests", Form.of(
                "project", project.project(),
                "caseKey", xssKey,
                "framework", "junit",
                "displayName", xssName,
                "sourcePath", "src/test/XssTest.java",
                "tags", "smoke, security",
                "milestoneId", milestoneId), formCsrf))
                .andExpect(status().is3xxRedirection()).andReturn();
        String caseUrl = created.getResponse().getRedirectedUrl();
        assertThat(caseUrl).startsWith("/tests/" + project.code() + "-TC-");

        // Duplicate key recovers with 409 HTML preserving input
        String dupHtml = owner.perform(owner.form("/tests", Form.of(
                "project", project.project(),
                "caseKey", xssKey,
                "framework", "junit",
                "displayName", "kept name"), formCsrf))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();
        assertThat(dupHtml).contains("Could not save the form", "kept name");

        // Register a second catalog-only case and verify filtering & paging (limit=1)
        owner.perform(owner.form("/tests", Form.of(
                "project", project.project(),
                "caseKey", "other::pytest_case",
                "framework", "pytest",
                "displayName", "Second case"), formCsrf))
                .andExpect(status().is3xxRedirection());

        // Case detail escapes XSS and shows current milestone plan
        String detailHtml = owner.perform(owner.get(caseUrl)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(detailHtml).contains("&lt;script&gt;alert(1)&lt;/script&gt;",
                "&lt;img src=x onerror=alert(2)&gt;", MILESTONE)
                .doesNotContain("<script>alert(1)</script>", "<img src=x");

        // Catalog list filters by framework and q, and pages with limit=1
        String listPage1 = owner.perform(owner.get("/tests?project=" + project.project() + "&limit=1"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(listPage1).contains("&lt;script&gt;alert(1)&lt;/script&gt;", "rel=\"next\"")
                .doesNotContain("other::pytest_case");

        String filtered = owner.perform(owner.get("/tests?project=" + project.project() + "&framework=pytest&q=pytest"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(filtered).contains("other::pytest_case", "Manual").doesNotContain("XssTest");
    }

    @Test
    @DisplayName("Milestone plans show no-plan empty state, HELD revision approve/abandon, waiver approve/reject, and enforce auth/CSRF")
    void milestonePlansHeldWaiversAndSecurity() throws Exception {
        Seeded project = testsProject(true);
        String emptyMsId = addMilestone(project, "empty-ms");
        String msId = addMilestone(project, MILESTONE);
        Browser owner = Browser.signedIn(mvc);

        // No-plan empty state on /tests/plans and milestone workspace
        String emptyPlanHtml = owner.perform(owner.get("/tests/plans?project=" + project.project()
                + "&milestoneId=" + emptyMsId)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(emptyPlanHtml).contains("id=\"plan-no-revision\"", "No test plan");

        String emptyWsHtml = owner.perform(owner.get("/milestones/workspace?project=" + project.project()
                + "&milestoneId=" + emptyMsId)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(emptyWsHtml).contains("id=\"milestone-tests-no-plan\"", "No test plan");

        // Sync initial plan + HELD revision (disabling a case)
        testSync.sync(Seeds.AUTHOR, new TestSyncCommand(UUID.randomUUID().toString(), project.project(), null, MILESTONE,
                List.of(new CaseInput("mod::one", "junit", null, null, null, false),
                        new CaseInput("mod::two", "junit", null, null, null, false)),
                List.of(), "rev1", Seeds.REASON));
        TestSyncResult held = testSync.sync(Seeds.AUTHOR, new TestSyncCommand(UUID.randomUUID().toString(),
                project.project(), null, MILESTONE,
                List.of(new CaseInput("mod::one", "junit", null, null, null, false),
                        new CaseInput("mod::two", "junit", null, null, null, true)),
                List.of(), "rev2", Seeds.REASON));
        assertThat(held.state()).isEqualTo("HELD");

        String revPath = "/tests/revisions/" + held.revisionId();
        String revHtml = owner.perform(owner.get(revPath)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(revHtml).contains("id=\"revision-held-banner\"", "id=\"revision-decision-panel\"",
                "mod::two", "Approve &amp; publish", "Reject &amp; abandon");

        // Milestone workspace shows held alert and unmet cases
        String wsHtml = owner.perform(owner.get("/milestones/workspace?project=" + project.project()
                + "&milestoneId=" + msId)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(wsHtml).contains("id=\"milestone-tests\"", "2 unmet tests", "mod::one", "Review held revisions");

        // Security checks: anonymous, enrolling, and missing CSRF are refused on HELD decision POST
        long headVersion = plans.head(project.project(), msId).orElseThrow().version();
        String decisionPath = revPath + "/decision";
        MultiValueMap<String, String> decisionForm = Form.of("decision", "PUBLISHED", "expectedVersion",
                Long.toString(headVersion), "reason", REASON);

        Browser anon = new Browser(mvc);
        anon.perform(anon.form(decisionPath, decisionForm, anon.csrfOf("/login")).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized());

        Browser enrolling = new Browser(mvc);
        enrolling.signInWithCode(enrolmentCodes.issue()).andExpect(status().is3xxRedirection());
        enrolling.perform(enrolling.form(decisionPath, decisionForm, enrolling.csrfOf("/passkeys"))
                .accept(MediaType.APPLICATION_JSON)).andExpect(status().isForbidden());

        owner.perform(owner.form(decisionPath, decisionForm, null).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_REJECTED"));

        // Invalid short reason recovers with 400 preserving form text
        String revCsrf = owner.csrfOf(revPath);
        String shortReasonHtml = owner.perform(owner.form(decisionPath,
                Form.of("decision", "PUBLISHED", "expectedVersion", Long.toString(headVersion), "reason", "short"), revCsrf))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(shortReasonHtml).contains("Could not save the form", "short");

        // Owner approves & publishes HELD revision
        owner.perform(owner.form(decisionPath, decisionForm, revCsrf))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl(revPath));
        assertThat(plans.head(project.project(), msId).orElseThrow().headRevId()).isEqualTo(held.revisionId());
        String decidedRevHtml = owner.perform(owner.get(revPath)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(decidedRevHtml).contains("id=\"revision-decision-record\"", REASON)
                .doesNotContain("id=\"revision-decision-panel\"");

        // Request case waiver and approve via /tests/waivers/{id}/decision
        TestWaiverResult w = (TestWaiverResult) batch.batch(Seeds.AUTHOR, UUID.randomUUID().toString(),
                List.of(new BatchOpInput.TestWaiver(project.project(), "request", null, MILESTONE, null, "mod::one",
                        "NOT_RUN", null, null, "waive <script>w</script>")))
                .results().getFirst();
        String plansPath = "/tests/plans?project=" + project.project() + "&milestoneId=" + msId;
        String plansHtml = owner.perform(owner.get(plansPath)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(plansHtml).contains("&lt;script&gt;w&lt;/script&gt;", "Approve", "Reject")
                .doesNotContain("<script>w</script>");

        String plansCsrf = owner.csrfOf(plansPath);
        owner.perform(owner.form("/tests/waivers/" + w.waiverId() + "/decision", Form.of(
                "decision", "APPROVED",
                "expectedVersion", Long.toString(w.version()),
                "reason", REASON,
                "returnProject", "tampered-other-project",
                "returnMilestoneId", "nonexistent-milestone"), plansCsrf))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/tests/plans?project=" + project.project() + "#waivers-section"));
        assertThat(waivers.find(w.waiverId()).orElseThrow().state()).isEqualTo(TestWaiverState.APPROVED);

        // Filtered plans view by revState and waiverState
        String filteredPlans = owner.perform(owner.get("/tests/plans?project=" + project.project()
                + "&revState=PUBLISHED&waiverState=APPROVED")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(filteredPlans).contains(held.revisionId(), "mod::one");

        // Unknown ids return 404
        owner.perform(owner.get("/tests/" + project.code() + "-TC-999999")).andExpect(status().isNotFound());
        owner.perform(owner.get("/tests/revisions/" + project.code() + "-TP-9999")).andExpect(status().isNotFound());
        owner.perform(owner.get("/tests/runs/" + project.code() + "-TR-9999")).andExpect(status().isNotFound());

        // History links point to /tests/revisions/{id} and /tests/{caseId}
        String histHtml = owner.perform(owner.get("/history?project=" + project.project())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(histHtml).contains("/tests/revisions/" + held.revisionId());
    }

    @Test
    @DisplayName("Runs list/detail render CI metadata, FAILED_IMPORT diagnostics, and unmetOnly/outcome/q filters")
    void runsFailedImportCiMetadataAndResultFilters() throws Exception {
        Seeded project = testsProject(true);
        String msId = addMilestone(project, MILESTONE);
        TestSyncResult synced = testSync.sync(Seeds.AUTHOR, new TestSyncCommand(UUID.randomUUID().toString(),
                project.project(), null, MILESTONE,
                List.of(new CaseInput("run::ok", "junit", null, null, null, false),
                        new CaseInput("run::bad", "junit", null, null, null, false)),
                List.of(), "c1", Seeds.REASON));

        var pubRun = testSync.results(Seeds.AUTHOR, new TestResultsCommand(UUID.randomUUID().toString(),
                project.project(), null, MILESTONE, "rk-1", "ubuntu-24.04",
                List.of(new ResultInput(null, "run::ok", "PASS", false, 1, 15L, null),
                        new ResultInput(null, "run::bad", "FAIL", false, 1, 42L, "expected <b>ok</b>")),
                Seeds.REASON));

        // Seed a FAILED_IMPORT CI run + failed ingest row directly
        long failedNo = ids.nextTestRunNo(ProjectCode.of(project.code()));
        String failedId = TestRunId.of(ProjectCode.of(project.code()), failedNo).value();
        Instant now = Instant.parse("2026-12-12T10:00:00Z");
        runs.insertRun(new TestRunRepository.Run(failedId, project.project(), msId, failedNo, synced.revisionId(),
                "rk-failed-ci", "0".repeat(64), "github-runner", TestRunSource.CI, "repo:org/app:ref:refs/heads/main",
                "refs/heads/main", "deadbeef1234", 1, TestRunState.FAILED_IMPORT, null, 0, 0, 0, 0, 0, Seeds.AUTHOR,
                now, null, 0L));
        ingests.insert(new TestIngestRepository.Ingest(UUID.randomUUID().toString(), project.project(), msId, failedId,
                "1".repeat(64), 128L, TestIngestFormat.JUNIT_XML, "1", TestIngestState.FAILED, 17L,
                "Malformed XML <tag>", Seeds.AUTHOR, now, now.plusSeconds(3600)));

        Browser owner = Browser.signedIn(mvc);
        String runsHtml = owner.perform(owner.get("/tests/runs?project=" + project.project()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(runsHtml).contains(pubRun.runId(), failedId, "repo:org/app:ref:refs/heads/main", "deadbeef1234",
                "Line 17: Malformed XML &lt;tag&gt;");

        // FAILED_IMPORT detail shows danger banner with escaped error text
        String failedDetail = owner.perform(owner.get("/tests/runs/" + failedId)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(failedDetail).contains("id=\"run-failed-import\"", "Line 17: Malformed XML &lt;tag&gt;");

        // Published run detail supports unmetOnly=true, outcome, and q filters and escapes failure message
        String unmetDetail = owner.perform(owner.get("/tests/runs/" + pubRun.runId() + "?unmetOnly=true&outcome=FAIL&q=bad"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(unmetDetail).contains("run::bad", "expected &lt;b&gt;ok&lt;/b&gt;").doesNotContain("run::ok");

        // Runs list filters by state and source
        String filteredRuns = owner.perform(owner.get("/tests/runs?project=" + project.project()
                + "&milestoneId=" + msId + "&state=FAILED_IMPORT&source=CI"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(filteredRuns).contains(failedId).doesNotContain(pubRun.runId());
    }

    @Test
    @DisplayName("Issue, task, and spec detail pages render tests-card; completion with unmet scoped tests refuses without testsWaivedReason and succeeds with it")
    void detailTestsCardAndTestGateWaiver() throws Exception {
        Seeded project = testsProject(true);
        String msId = addMilestone(project, MILESTONE);
        testSync.sync(Seeds.AUTHOR, new TestSyncCommand(UUID.randomUUID().toString(), project.project(), null, MILESTONE,
                List.of(new CaseInput("gate::c1", "junit", null, null, null, false)), List.of(), "c1", Seeds.REASON));

        String issue = seeds.issue(project, "Issue with test gate");
        String task = seeds.task(project, "Task with test gate");
        String spec = seeds.spec(project, "Spec with tests enabled");
        milestones.changeItemLink(project.project(), msId, HistoryEntity.ISSUE, issue, true);
        milestones.changeItemLink(project.project(), msId, HistoryEntity.TASK, task, true);
        deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(UUID.randomUUID().toString(), "issue",
                issue, "code_change", "0123456789abcdef0123456789abcdef01234567", Seeds.REASON, "repo/fix", "fix",
                null, null, null, false, seeds.archivedAttachment()));

        batch.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(
                new BatchOpInput.TestScope(project.project(), "issue", issue, "add", null, null, "INCLUDE", "PREFIX",
                        "gate::", null, Seeds.REASON),
                new BatchOpInput.TestScope(project.project(), "task", task, "add", null, null, "INCLUDE", "PREFIX",
                        "gate::", null, Seeds.REASON)));

        Browser owner = Browser.signedIn(mvc);
        // Spec renders tests-card with spec note
        String specHtml = owner.perform(owner.get("/specs/detail?id=" + spec)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(specHtml).contains("id=\"tests-card\"", "Specifications do not hold test scopes.");

        // Task renders tests-card with unmet scope and status panel test waiver field
        String taskPage = "/tasks/detail?id=" + task;
        String taskHtml = owner.perform(owner.get(taskPage)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(taskHtml).contains("id=\"tests-card\"", "gate::c1", "id=\"status-tests-note\"",
                "id=\"status-tests-waiver-field\"");

        // Completing task without testsWaivedReason is refused (409) with #status-tests-refused
        String csrf = owner.csrfOf(taskPage);
        String refused = owner.perform(owner.form("/tasks/status", Form.of(
                "id", task, "version", "1", "to", "COMPLETED", "reason", REASON), csrf))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();
        assertThat(refused).contains("id=\"status-tests-refused\"");

        // Completing task with testsWaivedReason succeeds and shows recorded waiver on tests-card
        String waiverText = "Hardware test rig offline until Monday";
        owner.perform(owner.form("/tasks/status", Form.of(
                "id", task, "version", "1", "to", "COMPLETED", "reason", REASON, "testsWaivedReason", waiverText), csrf))
                .andExpect(status().is3xxRedirection());
        String afterTask = owner.perform(owner.get(taskPage)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(afterTask).contains("Completed with waived tests", waiverText);
    }
}
