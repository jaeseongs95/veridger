// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.console.Links;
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
import org.veridger.application.write.TestResultsCommand.PartInput;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncCommand.TestInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.WriteResult.TestWaiverResult;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestTagState;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.TestRunId;
import org.veridger.testing.TestOwners;

/**
 * End-to-end MockMvc tests for the v17 "Tests & Verifications" console: 5-tab navigation (Cases, Tags, Runs, Waivers,
 * Verifications), removed plan routes (404), project-owned test case registration/editing/multi-milestone linking,
 * prior_id 302 redirect, bulk-link/carry-over operations, case waiver decisions with auth/CSRF, FAILED_IMPORT ingest
 * diagnostics, detail-page tests-card + test gate refusal/waiver, SafeMarkdown + XSS escaping, and ko/en locales.
 */
@VeridgerKind("INT")
@AdminTest
class TestsConsoleTest {

    private static final String MILESTONE = "17.0.0";
    private static final String MILESTONE_NEXT = "17.1.0";
    private static final String REASON = "the owner reviewed and decided at the console";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private Links links;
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
    private TestCaseRepository cases;
    @Autowired
    private TestTagRepository tags;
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
    @Autowired
    private org.springframework.jdbc.core.simple.JdbcClient jdbc;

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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7887")
    @Test
    @DisplayName("Disabled projects hide test tabs and render disabled empty state; enabled projects show the 5-tab nav and 404 removed plan routes")
    void disabledAndEnabledNavigationAndLocales() throws Exception {
        Seeded off = seeds.project();
        Seeded on = testsProject(true);
        Browser owner = Browser.signedIn(mvc);

        // Disabled project on /verifications hides test tabs and links to /projects
        String verOff = owner.perform(owner.get("/verifications?project=" + off.project())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(verOff).contains("Tests &amp; Verifications", "href=\"/projects\"")
                .doesNotContain("href=\"/tests/waivers?project=" + off.project());

        // Disabled project on /tests, /tests/tags, /tests/waivers, /tests/runs, /tests/new renders empty state + /projects link
        for (String path : List.of("/tests", "/tests/tags", "/tests/waivers", "/tests/runs", "/tests/new")) {
            String html = owner.perform(owner.get(path + "?project=" + off.project())).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertThat(html).contains("id=\"tests-disabled-state\"", "href=\"/projects\"");
        }

        // Enabled project shows all 5 tabs and Korean labels on Accept-Language: ko
        String enHtml = owner.perform(owner.get("/tests?project=" + on.project())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(enHtml).contains("Tests &amp; Verifications", "href=\"/tests?project=" + on.project() + "\"",
                "href=\"/tests/tags?project=" + on.project() + "\"",
                "href=\"/tests/waivers?project=" + on.project() + "\"",
                "href=\"/tests/runs?project=" + on.project() + "\"",
                "href=\"/verifications?project=" + on.project() + "\"");

        String koHtml = owner.perform(owner.get("/tests?project=" + on.project())
                .header(HttpHeaders.ACCEPT_LANGUAGE, "ko")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(koHtml).contains("테스트·검증", "케이스", "태그", "면제·운영", "실행", "검증 기록");

        // Removed v16 plan routes return 404
        owner.perform(owner.get("/tests/plans?project=" + on.project())).andExpect(status().isNotFound());
        owner.perform(owner.get("/tests/revisions/" + on.code() + "-TP-0001")).andExpect(status().isNotFound());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7378")
    @Test
    @DisplayName("Test case registration (manual + automated), QA spec Markdown/XSS safety, editing, multi-milestone linking, filters, and keyset paging")
    void catalogRegistrationEditMilestoneLinksFiltersAndXssEscaping() throws Exception {
        Seeded project = testsProject(false);
        String ms1 = addMilestone(project, MILESTONE);
        String ms2 = addMilestone(project, MILESTONE_NEXT);
        Browser owner = Browser.signedIn(mvc);
        String xssInputs = "amount = <script>alert(1)</script>";
        String xssTitle = "Display <img src=x onerror=alert(2)>";
        String mdPurpose = "Verify **purpose** line 1\nline 2 with <script>alert(3)</script>";

        for (String name : List.of("smoke", "security")) {
            tags.insert(new TestTagRepository.Tag(project.project(), name.toUpperCase(Locale.ROOT), name, TestTagState.ACTIVE, 0,
                    "user:owner", Instant.parse("2026-12-23T00:00:00Z")));
        }

        String formCsrf = owner.csrfOf("/tests/new?project=" + project.project());
        var created = owner.perform(owner.form("/tests", Form.of(
                "project", project.project(),
                "kind", "UNIT",
                "title", xssTitle,
                "purpose", mdPurpose,
                "preconditions", "User signed in",
                "inputs", xssInputs,
                "steps", "1. Open page\n2. Submit form",
                "expectedResult", "Saved **cleanly**",
                "postconditions", "The draft is gone",
                "environment", "Desktop browser",
                "priority", "P1",
                "tags", "SMOKE",
                "tags", "SECURITY",
                "milestoneIds", ms1,
                "operationKey", UUID.randomUUID().toString()), formCsrf))
                .andExpect(status().is3xxRedirection()).andReturn();
        String caseUrl = Objects.requireNonNull(created.getResponse().getRedirectedUrl());
        assertThat(caseUrl).startsWith("/tests/" + project.code() + "-TC-UNIT-");
        String caseId = caseUrl.substring("/tests/".length());

        // Register a second manual catalog-only case with form operationKey and verify idempotent resubmit
        String manualOpKey = "manual-submit-" + java.util.UUID.randomUUID();
        var manualForm = Form.of(
                "project", project.project(),
                "kind", "MANUAL",
                "title", "Manual checkout flow",
                "purpose", "Verify manual operator approval path",
                "priority", "P2",
                "operationKey", manualOpKey);
        var manualCreated = owner.perform(owner.form("/tests", manualForm, formCsrf))
                .andExpect(status().is3xxRedirection()).andReturn();
        String manualUrl = manualCreated.getResponse().getRedirectedUrl();
        assertThat(manualUrl).startsWith("/tests/" + project.code() + "-TC-MANUAL-");
        var manualResubmitted = owner.perform(owner.form("/tests", manualForm, formCsrf))
                .andExpect(status().is3xxRedirection()).andReturn();
        assertThat(manualResubmitted.getResponse().getRedirectedUrl()).isEqualTo(manualUrl);
        assertThat(cases.activeCasesOfProject(project.project()).stream()
                .filter(c -> "Manual checkout flow".equals(c.title())).count()).isEqualTo(1L);

        // Case detail renders safe Markdown (<br />, <strong>) and escapes raw XSS payloads
        String detailHtml = owner.perform(owner.get(caseUrl)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(detailHtml).contains("&lt;script&gt;alert(1)&lt;/script&gt;",
                "&lt;img src=x onerror=alert(2)&gt;",
                "<strong>purpose</strong>", "<br />", "&lt;script&gt;alert(3)&lt;/script&gt;",
                "<strong>cleanly</strong>", "security", "The draft is gone", "Desktop browser", MILESTONE)
                .doesNotContain("<script>alert(1)</script>", "<script>alert(3)</script>", "<img src=x");
        // the edit form, the unlink form of the linked milestone and the two link forms each carry an operation key
        assertThat(Pattern.compile("name=\"operationKey\" value=\"[0-9a-f-]{36}\"")
                .matcher(detailHtml).results().count()).isEqualTo(4L);

        // Edit case QA fields and link/unlink a second milestone from the detail page
        String detailCsrf = owner.csrfOf(caseUrl);
        owner.perform(owner.form(caseUrl + "/edit", Form.of(
                "projectId", project.project(),
                "expectedVersion", "0",
                "title", "Updated title",
                "purpose", "Updated purpose for QA audit",
                "priority", "P2",
                "state", "ACTIVE",
                "inputs", "amount = 3",
                "tags", "SMOKE",
                "operationKey", UUID.randomUUID().toString()), detailCsrf))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl(caseUrl));

        owner.perform(owner.form(caseUrl + "/milestones", Form.of(
                "milestoneId", ms2, "remove", "false", "operationKey", UUID.randomUUID().toString()), detailCsrf))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl(caseUrl));
        String afterLink = owner.perform(owner.get(caseUrl)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(afterLink).contains("Updated title", "Updated purpose for QA audit", MILESTONE, MILESTONE_NEXT);
        assertThat(cases.findCase(caseId).orElseThrow()).as("an emptied field is cleared").satisfies(edited -> {
            assertThat(edited.inputs()).isEqualTo("amount = 3");
            assertThat(edited.postconditions()).isNull();
            assertThat(edited.environment()).isNull();
        });
        assertThat(tags.tagsOfCases(project.project(), List.of(caseId)).get(caseId)).extracting(TestTagRepository.Tag::code)
                .containsExactly("SMOKE");

        owner.perform(owner.form(caseUrl + "/milestones", Form.of(
                "milestoneId", ms2, "remove", "true", "operationKey", UUID.randomUUID().toString()), detailCsrf))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl(caseUrl));

        // Catalog list filters by kind/priority/q and pages with limit=1
        String listPage1 = owner.perform(owner.get("/tests?project=" + project.project() + "&limit=1"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(listPage1).contains("rel=\"next\"");

        String filtered = owner.perform(owner.get("/tests?project=" + project.project() + "&kind=MANUAL&q=Manual"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(filtered).contains("Manual checkout flow").doesNotContain(caseId);

        // Unknown case id returns 404
        owner.perform(owner.get("/tests/" + project.code() + "-TC-UNIT-9999")).andExpect(status().isNotFound());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7379")
    @Test
    @DisplayName("Waivers & milestone operations: empty state, bulk-link/carry-over, waiver approve/reject, and auth/CSRF enforcement")
    void waiversBulkOperationsAndSecurity() throws Exception {
        Seeded project = testsProject(true);
        String emptyMsId = addMilestone(project, "empty-ms");
        String msId = addMilestone(project, MILESTONE);
        String targetMsId = addMilestone(project, MILESTONE_NEXT);
        Browser owner = Browser.signedIn(mvc);

        // Empty milestone on /tests/waivers and milestone workspace
        String emptyWsHtml = owner.perform(owner.get("/milestones/workspace?project=" + project.project()
                + "&milestoneId=" + emptyMsId)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(emptyWsHtml).contains("id=\"milestone-tests-empty\"", "No test cases linked");

        // Two cases of MILESTONE
        String moduleOne = seeds.testCase(project, "UNIT", "Module one check", MILESTONE);
        seeds.testCase(project, "UNIT", "Module two check", MILESTONE);

        // Milestone workspace shows unmet cases and links to /tests/waivers
        String wsHtml = owner.perform(owner.get("/milestones/workspace?project=" + project.project()
                + "&milestoneId=" + msId)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(wsHtml).contains("id=\"milestone-tests\"", "2 unmet tests", "Module one check",
                "/tests/waivers?project=" + project.project());

        // Carry over cases from MILESTONE to MILESTONE_NEXT via /tests/waivers/carry-over
        String waiversPath = "/tests/waivers?project=" + project.project() + "&milestoneId=" + msId;
        String waiversCsrf = owner.csrfOf(waiversPath);
        owner.perform(owner.form("/tests/waivers/carry-over", Form.of(
                "project", project.project(),
                "fromMilestoneId", msId,
                "toMilestoneId", targetMsId,
                "operationKey", UUID.randomUUID().toString()), waiversCsrf))
                .andExpect(status().is3xxRedirection());
        assertThat(cases.milestoneLinks(project.project(), targetMsId)).hasSize(2);

        // Bulk-link all active cases to emptyMsId via /tests/waivers/bulk-link
        owner.perform(owner.form("/tests/waivers/bulk-link", Form.of(
                "project", project.project(),
                "milestoneId", emptyMsId,
                "operationKey", UUID.randomUUID().toString()), waiversCsrf))
                .andExpect(status().is3xxRedirection());
        assertThat(cases.milestoneLinks(project.project(), emptyMsId)).hasSize(2);

        // Request case waiver and verify XSS escaping + auth/CSRF enforcement on decision POST
        TestWaiverResult w = (TestWaiverResult) batch.batch(Seeds.AUTHOR, UUID.randomUUID().toString(),
                List.of(new BatchOpInput.TestWaiver(project.project(), "request", null, MILESTONE, moduleOne,
                        "NOT_RUN", null, null, "waive <script>w</script>")))
                .results().getFirst();
        String waiversHtml = owner.perform(owner.get(waiversPath)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(waiversHtml).contains("&lt;script&gt;w&lt;/script&gt;", "Approve", "Reject")
                .doesNotContain("<script>w</script>");

        String decisionPath = "/tests/waivers/" + w.waiverId() + "/decision";
        MultiValueMap<String, String> decisionForm = Form.of(
                "decision", "APPROVED",
                "expectedVersion", Long.toString(w.version()),
                "reason", REASON,
                "returnProject", "tampered-other-project",
                "returnMilestoneId", "nonexistent-milestone",
                "operationKey", UUID.randomUUID().toString());

        Browser anon = new Browser(mvc);
        anon.perform(anon.form(decisionPath, decisionForm, anon.csrfOf("/login")).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized());

        Browser enrolling = new Browser(mvc);
        enrolling.signInWithCode(enrolmentCodes.issue()).andExpect(status().is3xxRedirection());
        enrolling.perform(enrolling.form(decisionPath, decisionForm, enrolling.csrfOf("/passkeys"))
                .accept(MediaType.APPLICATION_JSON)).andExpect(status().isForbidden());

        owner.perform(owner.form(decisionPath, decisionForm, null).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_REJECTED"));

        // Invalid short reason recovers with 400 preserving input
        String shortReasonHtml = owner.perform(owner.form(decisionPath, Form.of(
                "decision", "APPROVED",
                "expectedVersion", Long.toString(w.version()),
                "reason", "short",
                "returnProject", project.project(),
                "returnMilestoneId", msId,
                "operationKey", UUID.randomUUID().toString()), waiversCsrf))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(shortReasonHtml).contains("Could not save the form", "short");

        // Owner approves waiver -> redirects to /tests/waivers
        owner.perform(owner.form(decisionPath, decisionForm, waiversCsrf))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/tests/waivers?project=" + project.project() + "#waivers-section"));
        assertThat(waivers.find(w.waiverId()).orElseThrow().state()).isEqualTo(TestWaiverState.APPROVED);

        // Filtered waivers view by waiverState
        String filteredWaivers = owner.perform(owner.get("/tests/waivers?project=" + project.project()
                + "&waiverState=APPROVED")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(filteredWaivers).contains("Module one check");

        // Unknown run returns 404
        owner.perform(owner.get("/tests/runs/" + project.code() + "-TR-9999")).andExpect(status().isNotFound());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7888")
    @Test
    @DisplayName("Runs list/detail render CI metadata, FAILED_IMPORT diagnostics, and unmetOnly/outcome/q filters")
    void runsFailedImportCiMetadataAndResultFilters() throws Exception {
        Seeded project = testsProject(true);
        String msId = addMilestone(project, MILESTONE);
        String passing = seeds.testCase(project, "UNIT", "Run OK", MILESTONE);
        String failing = seeds.testCase(project, "UNIT", "Run Bad", MILESTONE);

        var pubRun = testSync.results(Seeds.AUTHOR, new TestResultsCommand(UUID.randomUUID().toString(),
                project.project(), null, MILESTONE, "rk-1", "ubuntu-24.04",
                List.of(new ResultInput(passing, "PASS", false, 1, 15L, null, null),
                        new ResultInput(failing, "FAIL", false, 1, 42L, "expected <b>ok</b>", null)),
                Seeds.REASON));

        // Seed a FAILED_IMPORT CI run + failed ingest row directly
        long failedNo = ids.nextTestRunNo(ProjectCode.of(project.code()));
        String failedId = TestRunId.of(ProjectCode.of(project.code()), failedNo).value();
        Instant now = Instant.parse("2026-12-12T10:00:00Z");
        runs.insertRun(new TestRunRepository.Run(failedId, project.project(), msId, failedNo,
                "rk-failed-ci", "0".repeat(64), "github-runner", TestRunSource.CI, "repo:org/app:ref:refs/heads/main",
                "refs/heads/main", "deadbeef1234", 1, TestRunState.FAILED_IMPORT, null, 0, 0, 0, 0, 0, Seeds.AUTHOR,
                now, null, 0L));
        ingests.insert(new TestIngestRepository.Ingest(UUID.randomUUID().toString(), project.project(), msId, failedId,
                "1".repeat(64), 128L, TestIngestFormat.JUNIT_XML, "2", TestIngestState.FAILED, 17L,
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
        assertThat(unmetDetail).contains("Run Bad", "expected &lt;b&gt;ok&lt;/b&gt;").doesNotContain("Run OK");

        // Runs list filters by state and source
        String filteredRuns = owner.perform(owner.get("/tests/runs?project=" + project.project()
                + "&milestoneId=" + msId + "&state=FAILED_IMPORT&source=CI"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(filteredRuns).contains(failedId).doesNotContain(pubRun.runId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7889")
    @Test
    @DisplayName("Issue, task, and spec detail pages render tests-card; completion with unmet scoped tests refuses without testsWaivedReason and succeeds with it")
    void detailTestsCardAndTestGateWaiver() throws Exception {
        Seeded project = testsProject(true);
        String msId = addMilestone(project, MILESTONE);
        String gateCase = seeds.testCase(project, "UNIT", "Gate case 1", MILESTONE);

        String issue = seeds.issue(project, "Issue with test gate");
        String task = seeds.task(project, "Task with test gate");
        String spec = seeds.spec(project, "Spec with tests enabled");
        milestones.changeItemLink(project.project(), msId, HistoryEntity.ISSUE, issue, true);
        milestones.changeItemLink(project.project(), msId, HistoryEntity.TASK, task, true);
        deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(UUID.randomUUID().toString(), "issue",
                issue, "code_change", "0123456789abcdef0123456789abcdef01234567", Seeds.REASON, "repo/fix", "fix",
                null, null, null, false, seeds.archivedAttachment()));

        batch.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(
                new BatchOpInput.TestScope(project.project(), "issue", issue, "add", null, null, "INCLUDE", "CASE",
                        gateCase, null, Seeds.REASON),
                new BatchOpInput.TestScope(project.project(), "task", task, "add", null, null, "INCLUDE", "CASE",
                        gateCase, null, Seeds.REASON)));

        Browser owner = Browser.signedIn(mvc);
        // Spec renders tests-card with spec note
        String specHtml = owner.perform(owner.get("/specs/detail?id=" + spec)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(specHtml).contains("id=\"tests-card\"", "Specifications do not hold test scopes.");

        // Task renders tests-card with unmet scope and status panel test waiver field
        String taskPage = "/tasks/detail?id=" + task;
        String taskHtml = owner.perform(owner.get(taskPage)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(taskHtml).contains("id=\"tests-card\"", "Gate case 1", "id=\"status-tests-note\"",
                "id=\"status-tests-waiver-field\"")
                .containsPattern("title=\"CASE\">Case number</span>\\s*<code>" + gateCase + "</code>");

        // Completing task without testsWaivedReason is refused (409) with #status-tests-refused
        String csrf = owner.csrfOf(taskPage);
        String refused = owner.perform(owner.form("/tasks/status", Form.of(
                "id", task, "version", "1", "to", "COMPLETED", "reason", REASON,
                "operationKey", UUID.randomUUID().toString()), csrf))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();
        assertThat(refused).contains("id=\"status-tests-refused\"");

        // Completing task with testsWaivedReason succeeds and shows recorded waiver on tests-card
        String waiverText = "Hardware test rig offline until Monday";
        owner.perform(owner.form("/tasks/status", Form.of(
                "id", task, "version", "1", "to", "COMPLETED", "reason", REASON, "testsWaivedReason", waiverText,
                "operationKey", UUID.randomUUID().toString()), csrf))
                .andExpect(status().is3xxRedirection());
        String afterTask = owner.perform(owner.get(taskPage)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(afterTask).contains("Completed with waived tests", waiverText);

        // Regression: Links routes project-level test_case history rows to /tests?project=<id>, case IDs to /tests/<id>
        assertThat(links.historyItemHref("test_case", project.project()))
                .isEqualTo("/tests?project=" + project.project());
        assertThat(links.historyItemHref("test_case", project.code() + "-TC-UNIT-0001"))
                .isEqualTo("/tests/" + project.code() + "-TC-UNIT-0001");
        assertThat(links.historyItemHref("test_case", project.code() + "-TC-000001"))
                .isEqualTo("/tests/" + project.code() + "-TC-000001");

        // Regression: /tests, /tests/new, /tests/waivers, /tests/runs include data-project-reload on project select
        Seeded secondProject = testsProject(false);
        for (String path : List.of("/tests", "/tests/new", "/tests/waivers", "/tests/runs")) {
            String pageHtml = owner.perform(owner.get(path + "?project=" + project.project()))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertThat(pageHtml).as("%s project select uses explicit reload without inline onchange", path)
                    .containsPattern("<select[^>]*name=\"project\"[^>]*data-project-reload=\"" + Pattern.quote(path) + "\"")
                    .doesNotContain("onchange=");
            assertThat(pageHtml).contains("value=\"" + secondProject.project() + "\"");
            if ("/tests/new".equals(path)) {
                assertThat(pageHtml).contains("data-project-reload-trigger");
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9784")
    @Test
    @DisplayName("the page of a task without a test scope tells what completion takes while the test gate is on: the tests "
            + "card, the note of the status panel and the refusal; with the gate off the card says so")
    void aTaskWithoutATestScopeTellsWhatCompletionTakes() throws Exception {
        Seeded gated = testsProject(true);
        String task = seeds.task(gated, "Task without a test scope");
        Browser owner = Browser.signedIn(mvc);
        String taskPage = "/tasks/detail?id=" + task;

        String html = owner.perform(owner.get(taskPage)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("No test scope attached.",
                "<p id=\"tests-card-needed\" class=\"hint\">This item can be completed only when it has a test scope whose cases "
                        + "are all met or waived, or with a test waiver reason.</p>",
                "This item has no test scope, or its scope matches no active test cases", "id=\"status-tests-waiver-field\"")
                .doesNotContain("The test gate is off for this project.");

        String refused = owner.perform(owner.form("/tasks/status", Form.of("id", task, "version", "1", "to", "COMPLETED",
                "reason", REASON, "operationKey", UUID.randomUUID().toString()), owner.csrfOf(taskPage)))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();
        assertThat(refused).contains("id=\"status-tests-refused\"",
                "This item cannot be completed without a test scope whose cases are all met");

        String open = seeds.task(testsProject(false), "Task of a project without the gate");
        String openHtml = owner.perform(owner.get("/tasks/detail?id=" + open)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(openHtml).contains("No test scope attached.", "The test gate is off for this project.")
                .doesNotContain("id=\"tests-card-needed\"", "id=\"status-tests-note\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7380")
    @Test
    @DisplayName("Legacy prior_id redirects 302, historical test_plan renders non-link in /history, edit 409 recovers with refreshed version, tampered projectId and missing CSRF are refused, and bulk-link is idempotent")
    void legacyPriorIdRedirectHistoryNonLinkEditConflictBulkIdempotencyAndCsrf() throws Exception {
        Seeded project = testsProject(false);
        Seeded otherProject = testsProject(false);
        String msId = addMilestone(project, MILESTONE);
        Browser owner = Browser.signedIn(mvc);

        // Register a test case via console
        String newCsrf = owner.csrfOf("/tests/new?project=" + project.project());
        MvcResult created = owner.perform(owner.form("/tests", Form.of(
                "project", project.project(),
                "kind", "UNIT",
                "title", "Legacy redirect & conflict case",
                "purpose", "Verify v17 web boundary invariants",
                "operationKey", UUID.randomUUID().toString()), newCsrf))
                .andExpect(status().is3xxRedirection()).andReturn();
        String caseLocation = Objects.requireNonNull(created.getResponse().getRedirectedUrl());
        assertThat(caseLocation).startsWith("/tests/" + project.code() + "-TC-UNIT-");
        String canonicalId = caseLocation.substring("/tests/".length());

        // 1. Legacy prior_id 302 redirect & unknown legacy ID 404
        String legacyId = project.code() + "-TC-000777";
        jdbc.sql("UPDATE test_case SET prior_id = :prior WHERE id = :id")
                .param("prior", legacyId).param("id", canonicalId).update();
        owner.perform(owner.get("/tests/" + legacyId))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "/tests/" + canonicalId));
        owner.perform(owner.get("/tests/" + project.code() + "-TC-999999"))
                .andExpect(status().isNotFound());
        owner.perform(owner.get("/tests/" + project.code().toLowerCase(java.util.Locale.ROOT) + "-TC-000777"))
                .andExpect(status().isBadRequest());

        // 2. Historical test_plan row in history renders as non-link span (never /tests/plans or /tests/revisions)
        String planId = project.code() + "-TP-0001";
        assertThat(links.historyItemHref("test_plan", planId)).isNull();
        jdbc.sql("""
                INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, changes, reason, operation_key, project_id)
                VALUES (:hid, CURRENT_TIMESTAMP, :author, 'ledger_author', 'DECLARED', 'TEST_PLAN', :eid, 'CREATE', '{}', 'historical plan record', :opk, :pid)
                """).param("hid", ids.next(org.veridger.database.repository.Counter.HISTORY)).param("eid", planId)
                .param("author", Seeds.AUTHOR).param("opk", UUID.randomUUID().toString())
                .param("pid", project.project()).update();
        String historyHtml = owner.perform(owner.get("/history?entity=test_plan"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(historyHtml)
                .containsPattern("<span class=\"cell-target\">\\s*<span class=\"badge\"[^>]*>[^<]+</span>\\s*"
                        + "<span class=\"code muted\">" + Pattern.quote(planId) + "</span>\\s*"
                        + "<span class=\"code muted\">#\\d+</span>")
                .doesNotContain("/tests/plans", "/tests/revisions");
        String testCaseHistoryHtml = owner.perform(owner.get("/history?project=" + project.project() + "&entity=test_case"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(testCaseHistoryHtml)
                .containsPattern("<span class=\"cell-target\">\\s*<span class=\"badge\"[^>]*>[^<]+</span>\\s*"
                        + "<a class=\"code\" href=\"/tests/" + Pattern.quote(canonicalId) + "\">"
                        + Pattern.quote(canonicalId) + "</a>\\s*<span class=\"code muted\">#\\d+</span>");

        // 3. Edit 409 optimistic-lock conflict reopens modal with preserved inputs AND refreshed expectedVersion
        String editCsrf = owner.csrfOf(caseLocation);
        owner.perform(owner.form(caseLocation + "/edit", Form.of(
                "projectId", project.project(),
                "expectedVersion", "0",
                "title", "First edit bumps version to 1",
                "purpose", "Updated purpose v1",
                "state", "ACTIVE",
                "operationKey", UUID.randomUUID().toString()), editCsrf))
                .andExpect(status().is3xxRedirection());
        String conflictHtml = owner.perform(owner.form(caseLocation + "/edit", Form.of(
                "projectId", project.project(),
                "expectedVersion", "0",
                "title", "Stale edit preserving user text",
                "purpose", "Preserved purpose text",
                "state", "ACTIVE",
                "operationKey", UUID.randomUUID().toString()), editCsrf))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();
        assertThat(conflictHtml).contains("data-open-on-load=\"true\"")
                .contains("Stale edit preserving user text")
                .contains("name=\"expectedVersion\" value=\"1\"")
                .containsPattern("<a class=\"button secondary btn-sm\" href=\"" + Pattern.quote(caseLocation)
                        + "\" data-spa-bypass=\"true\">Load latest</a>");
        // Retrying with the refreshed version succeeds
        owner.perform(owner.form(caseLocation + "/edit", Form.of(
                "projectId", project.project(),
                "expectedVersion", "1",
                "title", "Stale edit preserving user text",
                "purpose", "Preserved purpose text",
                "state", "ACTIVE",
                "operationKey", UUID.randomUUID().toString()), editCsrf))
                .andExpect(status().is3xxRedirection());

        // 4. Tampered projectId on edit is refused
        owner.perform(owner.form(caseLocation + "/edit", Form.of(
                "projectId", otherProject.project(),
                "expectedVersion", "2",
                "title", "Cross-project tamper",
                "purpose", "Must be rejected",
                "state", "ACTIVE",
                "operationKey", UUID.randomUUID().toString()), editCsrf))
                .andExpect(status().is4xxClientError());

        // 5. Bulk-link second run is idempotent (linked=0, skipped=1)
        String waiversCsrf = owner.csrfOf("/tests/waivers?project=" + project.project());
        MvcResult firstBulk = owner.perform(owner.form("/tests/waivers/bulk-link", Form.of(
                "project", project.project(), "milestoneId", msId,
                "operationKey", UUID.randomUUID().toString()), waiversCsrf))
                .andExpect(status().is3xxRedirection()).andReturn();
        assertThat((Object[]) firstBulk.getFlashMap().get("flashArgs")).containsExactly(1, 0);
        MvcResult secondBulk = owner.perform(owner.form("/tests/waivers/bulk-link", Form.of(
                "project", project.project(), "milestoneId", msId,
                "operationKey", UUID.randomUUID().toString()), waiversCsrf))
                .andExpect(status().is3xxRedirection()).andReturn();
        assertThat((Object[]) secondBulk.getFlashMap().get("flashArgs")).containsExactly(0, 1);

        // 6. Missing CSRF on all v17 test POST endpoints is refused 403
        owner.perform(owner.form("/tests", Form.of(
                "project", project.project(), "kind", "UNIT", "title", "t", "purpose", "p",
                "operationKey", UUID.randomUUID().toString()), null)).andExpect(status().isForbidden());
        owner.perform(owner.form(caseLocation + "/edit", Form.of(
                "projectId", project.project(), "expectedVersion", "2", "title", "t", "purpose", "p",
                "state", "ACTIVE"), null)).andExpect(status().isForbidden());
        owner.perform(owner.form(caseLocation + "/milestones", Form.of(
                "milestoneId", msId), null)).andExpect(status().isForbidden());
        owner.perform(owner.form(caseLocation + "/specs", Form.of(
                "specId", project.code() + "-S-0001"), null)).andExpect(status().isForbidden());
        owner.perform(owner.form("/tests/waivers/bulk-link", Form.of(
                "project", project.project(), "milestoneId", msId,
                "operationKey", UUID.randomUUID().toString()), null)).andExpect(status().isForbidden());
        owner.perform(owner.form("/tests/waivers/carry-over", Form.of(
                "project", project.project(), "fromMilestoneId", msId, "toMilestoneId", msId,
                "operationKey", UUID.randomUUID().toString()), null))
                .andExpect(status().isForbidden());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9785")
    @Test
    @DisplayName("the page of a specification shows each case that checks it: whether a test is linked to it and where it stands in "
            + "each milestone")
    void aSpecificationShowsItsCasesAndWhereTheyStand() throws Exception {
        Seeded project = testsProject(false);
        addMilestone(project, MILESTONE);
        Browser owner = Browser.signedIn(mvc);
        String spec = seeds.spec(project, "Payment is stored once");
        String specPage = "/specs/detail?id=" + spec;
        assertThat(page(owner, specPage)).contains("No test case is linked to this specification.");

        String tested = seeds.testCase(project, "UNIT", "Stored once", MILESTONE);
        String untested = seeds.testCase(project, "UNIT", "Stored after a retry", MILESTONE);
        seeds.syncSuite(project, "backend", new TestInput("org.example.PayTest#once", "UNIT", List.of(tested), "junit",
                "src/test/java/org/example/PayTest.java", false));
        testSync.results(Seeds.AUTHOR, new TestResultsCommand(UUID.randomUUID().toString(), project.project(), null,
                MILESTONE, "rk-spec", "linux", List.of(new ResultInput(tested, "PASS", false, 1, 5L, null, null)),
                Seeds.REASON));
        for (String id : List.of(tested, untested)) {
            owner.perform(owner.form("/tests/" + id + "/specs", Form.of("specId", spec, "operationKey",
                    UUID.randomUUID().toString()), owner.csrfOf("/tests/" + id)))
                    .andExpect(redirectedUrl("/tests/" + id));
        }

        String html = page(owner, specPage);
        assertThat(rowOf(html, tested)).contains("Stored once", ">Linked<", ">" + MILESTONE + "<", ">Met<");
        assertThat(rowOf(html, untested)).contains("Stored after a retry", ">None<", ">" + MILESTONE + "<", ">Not run<");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9786")
    @Test
    @DisplayName("the page of a run shows what a test gave for each environment and set of values, and a test that gave one result "
            + "has no such list")
    void aRunShowsTheResultsOfEachEnvironmentAndValue() throws Exception {
        Seeded project = testsProject(false);
        addMilestone(project, MILESTONE);
        String several = seeds.testCase(project, "UNIT", "Several results", MILESTONE);
        String single = seeds.testCase(project, "UNIT", "One result", MILESTONE);
        var run = testSync.results(Seeds.AUTHOR, new TestResultsCommand(UUID.randomUUID().toString(), project.project(), null,
                MILESTONE, "rk-parts", "ci", List.of(
                        new ResultInput(several, "FAIL", false, 1, 9L, null, List.of(
                                new PartInput("linux", "[1] amount=0", "PASS", false, 4L, null),
                                new PartInput("windows", "[1] amount=0", "FAIL", false, 5L, "expected <1>"))),
                        new ResultInput(single, "PASS", false, 1, 3L, null, null)),
                Seeds.REASON));

        String html = page(Browser.signedIn(mvc), "/tests/runs/" + run.runId());
        assertThat(rowOf(html, several)).contains("Results by environment and value (2)", ">linux<", ">windows<",
                "[1] amount=0", "expected &lt;1&gt;");
        assertThat(rowOf(html, single)).doesNotContain("Results by environment and value");
    }

    /** The English page at {@code uri}. */
    private static String page(Browser browser, String uri) throws Exception {
        return browser.perform(browser.get(uri).header(HttpHeaders.ACCEPT_LANGUAGE, "en")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    /** The table row of the page that names the case. */
    private static String rowOf(String html, String caseId) {
        return Pattern.compile("<tr\\b.*?</tr>", Pattern.DOTALL).matcher(html).results().map(MatchResult::group)
                .filter(row -> row.contains(">" + caseId + "</a>")).findFirst().orElseThrow();
    }
}
