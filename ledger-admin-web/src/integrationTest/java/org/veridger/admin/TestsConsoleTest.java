// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.console.Links;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.admin.support.Seeds;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.RecordVerificationCommand.ItemInput;
import org.veridger.application.write.RecordVerificationCommand.TargetInput;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.application.write.RecordVerificationService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestResultsCommand.PartInput;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestSyncCommand.TestInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestTagState;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.TestRunId;
import org.veridger.testing.TestOwners;
import org.veridger.testplatform.database.TestSql;

/**
 * End-to-end MockMvc tests for the "Tests" console: 3-tab navigation (Cases, Tags,
 * Runs), removed plan routes (404), project-owned test case registration/editing/multi-milestone linking,
 * prior_id 302 redirect, bulk-link/carry-over operations, FAILED_IMPORT ingest
 * diagnostics, detail-page tests-card + test gate refusal/waiver, SafeMarkdown + XSS escaping, and ko/en locales.
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class TestsConsoleTest {

    private static final String MILESTONE = "17.0.0";
    private static final String MILESTONE_NEXT = "17.1.0";
    private static final String REASON = "the owner reviewed and decided at the console";

    private final MockMvc mvc;

    private final Links links;
    private final Seeds seeds;
    private final GrantService grants;
    private final ProjectAttributeService attributes;
    private final MilestoneService milestones;
    private final MilestoneRepository milestoneRows;
    private final TestSyncService testSync;
    private final BatchService batch;
    private final RecordDeliverableService deliverables;
    private final ReviewService reviews;
    private final RecordVerificationService records;
    private final TestCaseRepository cases;
    private final TestTagRepository tags;
    private final TestRunRepository runs;
    private final TestIngestRepository ingests;
    private final IdAllocator ids;
    private final TestSql jdbc;

    private Seeded testsProject(boolean gateOn) {
        Seeded project = seeds.project();
        attributes.set(project.project(), List.of(
                new ProjectAttrInput("test_cases", List.of("Y"), null),
                new ProjectAttrInput("test_gate", List.of(gateOn ? "Y" : "N"), null)), null, TestOwners.OWNER);
        grants.grant(new GrantCommand(Seeds.AUTHOR, project.project(),
                List.of("test_sync", "test_upload", "test_scope"), null, null), TestOwners.OWNER);
        return project;
    }

    private String addMilestone(Seeded project, String name) {
        milestones.add(project.project(), name, "Test milestone");
        return milestones.list(project.project(), true).stream()
                .filter(m -> name.equals(m.name())).findFirst().orElseThrow().id();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7887")
    @Test
    @DisplayName("Tests and verifications are two entries of the menu; a project without test cases renders its empty state without the tags; a project with them offers the tags in a dialog, and the removed pages are gone")
    void disabledAndEnabledNavigationAndLocales() throws Exception {
        Seeded off = seeds.project();
        Seeded on = testsProject(true);
        Browser owner = Browser.signedIn(mvc);

        // The verification records are an entry of their own, without the tabs of the tests
        String verifications = owner.perform(owner.get("/verifications?project=" + on.project())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(verifications).contains("<a href=\"/verifications\" aria-current=\"page\">", "<a href=\"/tests\">")
                .doesNotContain("href=\"/tests?project=");

        // Disabled project on /tests, /tests/new renders empty state + /projects link
        for (String path : List.of("/tests", "/tests/new")) {
            String html = owner.perform(owner.get(path + "?project=" + off.project())).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertThat(html).contains("id=\"tests-disabled-state\"", "href=\"/projects\"").doesNotContain("modal-test-tags");
        }

        // Enabled project shows the dialog of the tags and Korean labels on Accept-Language: ko
        String enHtml = owner.perform(owner.get("/tests?project=" + on.project())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(enHtml).contains("<a href=\"/tests\" aria-current=\"page\">", "<a href=\"/verifications\">",
                "data-modal-open=\"modal-test-tags\"")
                .doesNotContain("href=\"/tests/tags", "href=\"/verifications?project=", "href=\"/tests/runs");

        String koHtml = owner.perform(owner.get("/tests?project=" + on.project())
                .header(HttpHeaders.ACCEPT_LANGUAGE, "ko")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(koHtml).contains("<span>테스트</span>", "<span>검증</span>", "태그 관리", "<label for=\"tag\">태그</label>").doesNotContain("면제·운영");

        // Removed v16 plan routes and the removed waiver tab return 404
        assertThat(owner.perform(owner.get("/tests/tags?project=" + on.project())).andReturn().getResponse().getStatus())
                .isIn(404, 405);
        owner.perform(owner.get("/tests/waivers?project=" + on.project())).andExpect(status().isNotFound());
        owner.perform(owner.get("/tests/runs?project=" + on.project())).andExpect(status().isNotFound());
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
            jdbc.inTransaction(() -> tags.insert(new TestTagRepository.Tag(project.project(), name.toUpperCase(Locale.ROOT), name, TestTagState.ACTIVE, 0,
                    "user:owner", Instant.parse("2026-12-23T00:00:00Z"))));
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
    @DisplayName("The page of a milestone links every active case and carries cases over from another milestone, on an active milestone and for the owner alone")
    void aMilestoneTakesTheCases() throws Exception {
        Seeded project = testsProject(true);
        String emptyMsId = addMilestone(project, "empty-ms");
        String msId = addMilestone(project, MILESTONE);
        String targetMsId = addMilestone(project, MILESTONE_NEXT);
        Browser owner = Browser.signedIn(mvc);

        // Empty milestone
        String emptyWsHtml = owner.perform(owner.get("/milestones/workspace?project=" + project.project()
                + "&kind=test_case&milestoneId=" + emptyMsId)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(emptyWsHtml).contains("Nothing is linked.", "data-modal-open=\"modal-link-cases\"");

        // Two cases of MILESTONE
        seeds.testCase(project, "UNIT", "Module one check", MILESTONE);
        seeds.testCase(project, "UNIT", "Module two check", MILESTONE);

        // The page shows the unmet cases, the way to all of them, and both actions; its own milestone is no source
        String workspace = "/milestones/workspace?project=" + project.project() + "&kind=test_case&milestoneId=";
        String wsHtml = owner.perform(owner.get(workspace + msId)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        assertThat(wsHtml).contains("Not met 2", "Module one check", "Module two check", "data-modal-open=\"modal-link-cases\"",
                "data-modal-open=\"modal-carry-over\"", "<option value=\"" + targetMsId + "\"")
                .doesNotContain("<option value=\"" + msId + "\"");

        String csrf = owner.csrfOf(workspace + targetMsId);
        MultiValueMap<String, String> carryOver = Form.of("project", project.project(), "milestoneId", targetMsId,
                "fromMilestoneId", msId, "operationKey", UUID.randomUUID().toString());

        MvcResult carried = owner.perform(owner.form("/milestones/workspace/cases/carry-over", carryOver, csrf))
                .andExpect(status().is3xxRedirection()).andReturn();
        assertThat((Object[]) carried.getFlashMap().get("flashArgs")).containsExactly(2, 0);
        assertThat(cases.milestoneLinks(project.project(), targetMsId)).hasSize(2);

        owner.perform(owner.form("/milestones/workspace/cases/link-all", Form.of("project", project.project(),
                "milestoneId", emptyMsId, "operationKey", UUID.randomUUID().toString()), csrf))
                .andExpect(status().is3xxRedirection());
        assertThat(cases.milestoneLinks(project.project(), emptyMsId)).hasSize(2);

        // A closed milestone offers neither action
        // its linked cases have no result, so the console would refuse to close it: the fixture sets the status itself
        jdbc.inTransaction(() -> {
            milestoneRows.updateStatus(project.project(), emptyMsId, MilestoneStatus.CLOSED);
        });
        assertThat(owner.perform(owner.get(workspace + emptyMsId)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString()).contains("Module one check").doesNotContain("modal-link-cases", "modal-carry-over");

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
        long failedNo = jdbc.inTransaction(() -> ids.nextTestRunNo(ProjectCode.of(project.code())));
        String failedId = TestRunId.of(ProjectCode.of(project.code()), failedNo).value();
        Instant now = Instant.parse("2026-12-12T10:00:00Z");
        jdbc.inTransaction(() -> runs.insertRun(new TestRunRepository.Run(failedId, project.project(), msId, failedNo,
                "rk-failed-ci", "0".repeat(64), "github-runner", TestRunSource.CI, "repo:org/app:ref:refs/heads/main",
                "refs/heads/main", "deadbeef1234", 1, TestRunState.FAILED_IMPORT, null, 0, 0, 0, 0, 0, Seeds.AUTHOR,
                now, null, 0L)));
        jdbc.inTransaction(() -> ingests.insert(new TestIngestRepository.Ingest(UUID.randomUUID().toString(), project.project(), msId, failedId,
                "1".repeat(64), 128L, TestIngestFormat.JUNIT_XML, "2", TestIngestState.FAILED, 17L,
                "Malformed XML <tag>", Seeds.AUTHOR, now, now.plusSeconds(3600))));

        Browser owner = Browser.signedIn(mvc);
        String runsHtml = owner.perform(owner.get("/milestones/workspace?kind=test_run&project=" + project.project()
                + "&milestoneId=" + msId))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(runsHtml).contains(pubRun.runId(), failedId, "refs/heads/main", "deadbeef1234",
                "Line 17: Malformed XML &lt;tag&gt;");

        // FAILED_IMPORT detail shows danger banner with escaped error text
        String failedDetail = owner.perform(owner.get("/tests/runs/" + failedId)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(failedDetail).contains("id=\"run-failed-import\"", "repo:org/app:ref:refs/heads/main", "Line 17: Malformed XML &lt;tag&gt;");

        // Published run detail supports unmetOnly=true, outcome, and q filters and escapes failure message
        String unmetDetail = owner.perform(owner.get("/tests/runs/" + pubRun.runId() + "?unmetOnly=true&outcome=FAIL&q=bad"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(unmetDetail).contains("Run Bad", "expected &lt;b&gt;ok&lt;/b&gt;").doesNotContain("Run OK");

        // Runs list filters by state and source
        String filteredRuns = owner.perform(owner.get("/milestones/workspace?kind=test_run&project=" + project.project()
                + "&milestoneId=" + msId + "&runState=FAILED_IMPORT&runSource=CI"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(filteredRuns).contains(failedId).doesNotContain(pubRun.runId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10457")
    @Test
    @DisplayName("the owner completes a specification that the coverage gate holds with the waiver reason of its status panel")
    void theOwnerCompletesAnUncheckedSpecificationWithAReason() throws Exception {
        Seeded project = testsProject(false);
        attributes.set(project.project(), List.of(new ProjectAttrInput("coverage_gate", List.of("Y"), null)), null,
                TestOwners.OWNER);
        String msId = addMilestone(project, MILESTONE);
        String spec = seeds.spec(project, "Spec held by the coverage gate");
        milestones.changeItemLink(project.project(), msId, HistoryEntity.SPEC, spec, true);
        Browser owner = Browser.signedIn(mvc);
        String specPage = "/specs/detail?id=" + spec;

        String html = owner.perform(owner.get(specPage)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("id=\"status-tests-note\"", "id=\"status-tests-waiver-field\"",
                "The coverage gate finds this record not checked by its test cases in: " + MILESTONE);
        owner.perform(owner.form("/specs/status", Form.of("id", spec, "version", "1", "to", "COMPLETED", "reason", REASON,
                "testsWaivedReason", "A document that no test can check", "operationKey", UUID.randomUUID().toString()),
                owner.csrfOf(specPage))).andExpect(status().is3xxRedirection());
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
                new BatchOpInput.TestLink(project.project(), "issue", issue, "add", null, null, "INCLUDE", "CASE",
                        gateCase, null, null, Seeds.REASON),
                new BatchOpInput.TestLink(project.project(), "task", task, "add", null, null, "INCLUDE", "CASE",
                        gateCase, null, null, Seeds.REASON)));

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
                .containsPattern("title=\"Case number\">Case number</span>\\s*<code>" + gateCase + "</code>");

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

        // Regression: /tests and /tests/new include data-project-reload on project select
        Seeded secondProject = testsProject(false);
        for (String path : List.of("/tests", "/tests/new")) {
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10358")
    @Test
    @DisplayName("the page of an issue or a task lists the cases that a reviewer asked back, and the owner takes one back there for a reason; a refusal shows the dialog again with what was typed")
    void theOwnerTakesARequestForACaseBack() throws Exception {
        Seeded project = testsProject(false);
        addMilestone(project, MILESTONE);
        String gone = seeds.testCase(project, "UNIT", "Case that left", MILESTONE);
        String milestone = seeds.milestoneId(project, MILESTONE);
        grants.grant(new GrantCommand("codex:asking-reviewer", project.project(), List.of("read", "verify"), null, null),
                TestOwners.OWNER);
        Browser owner = Browser.signedIn(mvc);
        for (HistoryEntity kind : List.of(HistoryEntity.ISSUE, HistoryEntity.TASK)) {
            boolean issue = kind == HistoryEntity.ISSUE;
            String id = issue ? seeds.issue(project, "Asked issue") : seeds.task(project, "Asked task");
            milestones.changeItemLink(project.project(), milestone, kind, id, true);
            batch.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(scope(project, kind, id, "INCLUDE", gone),
                    scope(project, kind, id, "EXCLUDE", gone)));
            long version = deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(UUID.randomUUID().toString(),
                    kind.token(), id, "code_change", "0123456789abcdef0123456789abcdef01234567", Seeds.REASON, "repo/fix", "fix",
                    null, null, null, true, seeds.archivedAttachment(), null, 1L)).version();
            long returned = reviews.review("codex:asking-reviewer", new TransitionCommand(UUID.randomUUID().toString(),
                    kind.token(), id, version, issue ? "OPEN" : "ACTIVE", Seeds.REASON, "https://evidence.example/1", null, null,
                    seeds.archivedAttachment("codex:asking-reviewer"), null, null, null, List.of(gone), null)).historyId();
            String page = issue ? "/issues/" + id : "/tasks/detail?id=" + id;
            String action = issue ? "/issues/" + id + "/cases/withdraw" : "/tasks/cases/withdraw?id=" + id;

            String shown = owner.perform(owner.get(page)).andExpect(status().isOk()).andReturn().getResponse()
                    .getContentAsString();
            assertThat(shown).contains("id=\"tests-card-asked\"", "action=\"" + action + "\"", "Not back and met yet",
                    "A reviewer asked for test cases back").contains("name=\"historyId\" value=\"" + returned + "\"");

            String refused = owner.perform(owner.form(action, withdraw(returned, gone, "too short"), owner.csrfOf(page)))
                    .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
            assertThat(refused).containsPattern("<dialog id=\"modal-case-withdraw-0\"[^>]*data-open-on-load=\"true\"")
                    .containsPattern("aria-invalid=\"true\"[^>]*>too short</textarea>")
                    // in the dialog that was sent only, not in the milestone panel as well
                    .containsOnlyOnce("data-refusal");
            // the dialog stands in the card of the tests, which opens with it
            assertThat(refused).containsPattern("<dialog id=\"card-tests\"[^>]*data-open-on-load=\"true\"");

            owner.perform(owner.form(action, withdraw(returned, gone, REASON), owner.csrfOf(page)))
                    .andExpect(status().is3xxRedirection());
            assertThat(owner.perform(owner.get(page)).andReturn().getResponse().getContentAsString())
                    .contains("The request for the test case was taken back.").doesNotContain("id=\"tests-card-asked\"");

            // the request is gone: a second page that still showed it is told so
            String late = owner.perform(owner.form(action, withdraw(returned, gone, REASON), owner.csrfOf(page)))
                    .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
            assertThat(late).containsOnlyOnce("data-refusal");
        }
    }

    private static BatchOpInput scope(Seeded project, HistoryEntity kind, String id, String mode, String caseId) {
        return new BatchOpInput.TestLink(project.project(), kind.token(), id, "add", null, null, mode, "CASE", caseId, null,
                null, Seeds.REASON);
    }

    private static MultiValueMap<String, String> withdraw(long historyId, String caseId, String reason) {
        return Form.of("historyId", Long.toString(historyId), "caseId", caseId, "reason", reason, "operationKey",
                UUID.randomUUID().toString());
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
                        + "are all met, or with a test waiver reason.</p>",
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
    @DisplayName("Legacy prior_id redirects 302, historical test_plan renders non-link in /history, edit 409 recovers with refreshed version, a tampered projectId is refused, and bulk-link is idempotent")
    void legacyPriorIdRedirectHistoryNonLinkEditConflictBulkIdempotency() throws Exception {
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
                """).param("hid", jdbc.inTransaction(() -> ids.next(org.veridger.database.repository.Counter.HISTORY))).param("eid", planId)
                .param("author", Seeds.AUTHOR).param("opk", UUID.randomUUID().toString())
                .param("pid", project.project()).update();
        String historyHtml = owner.perform(owner.get("/history?entity=test_plan"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(historyHtml)
                .containsPattern("<span class=\"code muted\" title=\"[^\"]* " + Pattern.quote(planId) + "\">#\\d+</span>")
                .doesNotContain("/tests/plans", "/tests/revisions");
        String testCaseHistoryHtml = owner.perform(owner.get("/history?project=" + project.project() + "&entity=test_case"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(testCaseHistoryHtml)
                .containsPattern("<a [^>]* href=\"/tests/" + Pattern.quote(canonicalId) + "\"[^>]*>#\\d+</a>");

        // 3. Edit 409 optimistic-lock conflict reopens modal with preserved inputs AND the expectedVersion that it sent
        String editCsrf = owner.csrfOf(caseLocation);
        owner.perform(owner.form(caseLocation + "/edit", Form.of(
                "projectId", project.project(),
                "expectedVersion", "0",
                "title", "First edit bumps version to 1",
                "purpose", "Updated purpose v1",
                "state", "ACTIVE",
                "operationKey", UUID.randomUUID().toString()), editCsrf))
                .andExpect(status().is3xxRedirection());
        MultiValueMap<String, String> staleEdit = Form.of(
                "projectId", project.project(),
                "expectedVersion", "0",
                "title", "Stale edit preserving user text",
                "purpose", "Preserved purpose text",
                "state", "ACTIVE",
                "operationKey", UUID.randomUUID().toString());
        String conflictHtml = owner.perform(owner.form(caseLocation + "/edit", staleEdit, editCsrf))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();
        assertThat(conflictHtml).contains("data-open-on-load=\"true\"")
                .contains("Stale edit preserving user text")
                .contains("name=\"expectedVersion\" value=\"0\"").doesNotContain("name=\"expectedVersion\" value=\"1\"")
                .containsPattern("<a [^>]*href=\"" + Pattern.quote(caseLocation)
                        + "\" data-spa-bypass=\"true\">Load latest</a>");
        // The form that came back, sent once more, does not undo the first edit either
        owner.perform(owner.form(caseLocation + "/edit", staleEdit, editCsrf)).andExpect(status().isConflict());
        assertThat(jdbc.sql("SELECT title FROM test_case WHERE id = :id").param("id", canonicalId).query(String.class).single())
                .isEqualTo("First edit bumps version to 1");
        // The page that was loaded anew shows the first edit and sends its version: the same text can be saved now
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
        String workspaceCsrf = owner.csrfOf("/milestones/workspace?project=" + project.project() + "&milestoneId=" + msId);
        MvcResult firstBulk = owner.perform(owner.form("/milestones/workspace/cases/link-all", Form.of(
                "project", project.project(), "milestoneId", msId,
                "operationKey", UUID.randomUUID().toString()), workspaceCsrf))
                .andExpect(status().is3xxRedirection()).andReturn();
        assertThat((Object[]) firstBulk.getFlashMap().get("flashArgs")).containsExactly(1, 0);
        MvcResult secondBulk = owner.perform(owner.form("/milestones/workspace/cases/link-all", Form.of(
                "project", project.project(), "milestoneId", msId,
                "operationKey", UUID.randomUUID().toString()), workspaceCsrf))
                .andExpect(status().is3xxRedirection()).andReturn();
        assertThat((Object[]) secondBulk.getFlashMap().get("flashArgs")).containsExactly(0, 1);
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10073")
    @Test
    @DisplayName("a case that was taken out before it was met is shown with who did it and why on the page of the issue, of the task and of the milestone; a page that lost none says nothing")
    void casesThatWereTakenOutAreShown() throws Exception {
        Seeded project = testsProject(true);
        String msId = addMilestone(project, MILESTONE);
        String gone = seeds.testCase(project, "UNIT", "The export keeps its columns", MILESTONE);
        String issue = seeds.issue(project, "Issue that loses a case");
        String task = seeds.task(project, "Task that loses a case");
        String untouched = seeds.task(project, "Task that loses nothing");
        milestones.changeItemLink(project.project(), msId, HistoryEntity.ISSUE, issue, true);
        milestones.changeItemLink(project.project(), msId, HistoryEntity.TASK, task, true);
        Browser owner = Browser.signedIn(mvc);
        String milestonePage = "/milestones/workspace?project=" + project.project() + "&milestoneId=" + msId + "&kind=test_case";
        assertThat(page(owner, milestonePage)).doesNotContain("id=\"milestone-dropped\"", "value=\"dropped\"");

        String why = "The export was removed";
        for (String action : List.of("add", "remove")) {
            Integer selector = "remove".equals(action) ? 1 : null;
            String kind = selector == null ? "CASE" : null;
            String pattern = selector == null ? gone : null;
            batch.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(
                    new BatchOpInput.TestLink(project.project(), "issue", issue, action, null, null, null, kind, pattern,
                            null, selector, why),
                    new BatchOpInput.TestLink(project.project(), "task", task, action, null, null, null, kind, pattern,
                            null, selector, why)));
        }

        for (String work : List.of("/issues/" + issue, "/tasks/detail?id=" + task)) {
            assertThat(page(owner, work)).as(work).contains("id=\"tests-card-dropped\"", ">" + gone + "</a>",
                    "The export keeps its columns", why);
        }
        assertThat(page(owner, "/tasks/detail?id=" + untouched)).contains("id=\"tests-card\"")
                .doesNotContain("tests-card-dropped");
        assertThat(page(owner, milestonePage)).contains("id=\"milestone-dropped\"", "Taken out before met 1");
        String row = rowOf(page(owner, milestonePage + "&view=dropped"), gone);
        assertThat(row).contains(">" + issue + "</a>", ">" + task + "</a>", why).doesNotContain("This milestone");
        assertThat(page(owner, milestonePage + "&view=dropped&q=nothing-like-it")).contains("Nothing matches.")
                .doesNotContain(">" + gone + "</a>");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10505")
    @Test
    @DisplayName("the page of a task lists a named case that was retired apart from the cases that count; a task without one has "
            + "no such list")
    void theCardListsRetiredNamedCases() throws Exception {
        Seeded project = testsProject(true);
        String msId = addMilestone(project, MILESTONE);
        String retired = seeds.testCase(project, "UNIT", "A case that no longer applies", MILESTONE);
        String task = seeds.task(project, "Task that names a retired case");
        String untouched = seeds.task(project, "Task that names none");
        milestones.changeItemLink(project.project(), msId, HistoryEntity.TASK, task, true);
        batch.batch(Seeds.AUTHOR, UUID.randomUUID().toString(),
                List.of(scope(project, HistoryEntity.TASK, task, "INCLUDE", retired)));
        testSync.saveCase(Seeds.AUTHOR, new TestCaseSaveCommand(UUID.randomUUID().toString(), project.project(), retired, 0L,
                null, null, null, null, null, null, null, null, null, null, null, null, "RETIRED", null, null, REASON));
        Browser owner = Browser.signedIn(mvc);

        String html = page(owner, "/tasks/detail?id=" + task);

        assertThat(html).containsSubsequence("id=\"tests-card-retired\"", "Named cases that were retired",
                "href=\"/tests/" + retired + "\">" + retired + "</a>");
        assertThat(page(owner, "/tasks/detail?id=" + untouched)).doesNotContain("tests-card-retired");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10506")
    @Test
    @DisplayName("the page of a code change shows a skipped test result in Korean, and the page of a verification lists no "
            + "result for a case that was only skipped")
    void aSkippedResultIsShownInKorean() throws Exception {
        Seeded project = testsProject(false);
        grants.grant(new GrantCommand(Seeds.AUTHOR, project.project(), List.of("verification_record"), null, null),
                TestOwners.OWNER);
        String msId = addMilestone(project, MILESTONE);
        String skipped = seeds.testCase(project, "UNIT", "Skipped case", MILESTONE);
        String issue = seeds.issue(project, "Issue with a skipped case");
        milestones.changeItemLink(project.project(), msId, HistoryEntity.ISSUE, issue, true);
        batch.batch(Seeds.AUTHOR, UUID.randomUUID().toString(),
                List.of(scope(project, HistoryEntity.ISSUE, issue, "INCLUDE", skipped)));
        String runId = testSync.results(Seeds.AUTHOR, new TestResultsCommand(UUID.randomUUID().toString(),
                project.project(), null, MILESTONE, "rk-skip", "linux",
                List.of(new ResultInput(skipped, "SKIP", false, 1, 1L, null, null)),
                Seeds.REASON)).runId();
        String commit = "0123456789abcdef0123456789abcdef01234567";
        jdbc.sql("UPDATE test_run SET ci_commit = ? WHERE id = ?").params(commit, runId).update();
        long deliverable = deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(UUID.randomUUID().toString(),
                "issue", issue, "code_change", commit, Seeds.REASON, "repo/fix", "fix", null, null, null, false,
                seeds.archivedAttachment())).deliverableId();
        seeds.tick();
        String verification = records.recordVerification(Seeds.AUTHOR, new RecordVerificationCommand(UUID.randomUUID().toString(),
                project.project(), List.of(new TargetInput("issue", issue)), "Ran the checks",
                List.of(new ItemInput("check", "ran it", "it works", "it did not", "FAIL")), "FAIL", Seeds.REASON, null,
                "bench", null)).id();
        Browser owner = Browser.signedIn(mvc);

        // the code change lists every result of the runs on its commit
        String change = owner.perform(owner.get("/deliverables/" + deliverable).header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(change).containsPattern("href=\"/tests/" + skipped + "\">" + skipped
                + "</a>\\s*<span class=\"[^\"]*\">건너뜀</span>");
        // a skip says nothing about its case, so the verification has no last result to list
        assertThat(page(owner, "/verifications/" + verification)).contains(verification)
                .doesNotContain("id=\"verification-results\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10314")
    @Test
    @DisplayName("the list of the test cases has the ID in its first column, one line of the title, and of the milestones the newest by the order of the project with the number of the others")
    void theListShowsTheIdFirstAndTheNewestMilestone() throws Exception {
        Seeded project = testsProject(false);
        String longTitle = "The export keeps its columns ".repeat(8).strip();
        List<String> names = List.of("5.0.0", "9.0.0", "1.0.0", "8.0.0", "2.0.0", "4.0.0");
        List<String> msIds = names.stream().map(name -> addMilestone(project, name)).toList();
        String inAll = seeds.testCase(project, "UNIT", longTitle, names.getFirst());
        String inOne = seeds.testCase(project, "UNIT", "Short title", names.getFirst());
        batch.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), msIds.stream().skip(1).<BatchOpInput>map(id ->
                new BatchOpInput.Link("test_case_milestone", inAll, id, REASON, false)).toList());
        Browser owner = Browser.signedIn(mvc);

        String html = page(owner, "/tests?project=" + project.project());
        List<String> headers = Pattern.compile("<th\\b[^>]*>([^<]*)</th>").matcher(html).results().map(r -> r.group(1)).toList();
        assertThat(headers).containsExactly("ID", "Summary", "Kind", "Milestone", "State", "Registered");

        String row = rowOf(html, inAll);
        assertThat(row).contains("milestoneId=" + msIds.getLast() + "\"", ">4.0.0</a>", ">+5 more</span>",
                "/tests/" + inAll + "?from=", "#case-milestones-heading\"", "title=\"" + longTitle + "\"")
                .doesNotContain(names.subList(0, 5)).doesNotContain(">" + longTitle + "<");
        assertThat(rowOf(html, inOne)).contains(">5.0.0</a>", ">Short title</a>").doesNotContain("more</span>");

        String korean = owner.perform(owner.get("/tests?project=" + project.project()).header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(rowOf(korean, inAll)).contains(">4.0.0</a>", ">외 5건</span>");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10339")
    @Test
    @DisplayName("the list shows the summary of a test case, and the start of its title once the edit form clears the summary")
    void theListShowsTheSummaryOfACase() throws Exception {
        Seeded project = testsProject(false);
        String longTitle = "The export keeps its columns ".repeat(8).strip();
        Browser owner = Browser.signedIn(mvc);
        String list = "/tests?project=" + project.project();
        String url = Objects.requireNonNull(owner.perform(owner.form("/tests", Form.of("project", project.project(),
                "kind", "UNIT", "title", longTitle, "summary", "Columns of the export", "purpose", "Why",
                "operationKey", UUID.randomUUID().toString()), owner.csrfOf("/tests/new?project=" + project.project())))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl());
        String id = url.substring("/tests/".length());

        assertThat(rowOf(page(owner, list), id)).contains(">Columns of the export</a>", "title=\"" + longTitle + "\"")
                .doesNotContain(">The export keeps");
        assertThat(page(owner, url)).contains("<dd>Columns of the export</dd>",
                "name=\"summary\" type=\"text\" maxlength=\"100\" value=\"Columns of the export\"");

        owner.perform(owner.form(url + "/edit", Form.of("projectId", project.project(), "expectedVersion", "0",
                "title", longTitle, "summary", "", "purpose", "Why", "state", "ACTIVE",
                "operationKey", UUID.randomUUID().toString()), owner.csrfOf(url))).andExpect(status().is3xxRedirection());
        assertThat(rowOf(page(owner, list), id)).contains(">The export keeps").doesNotContain("Columns of the export");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10422")
    @Test
    @DisplayName("the tests card of a task shows where each item stands, its met and unmet counts lead to the lists of those "
            + "cases, and the page of a case and the list of the coverage page show the commit of its last result")
    void theCardShowsItemStandingsAndItsCountsLeadToTheirCases() throws Exception {
        Seeded project = testsProject(true);
        addMilestone(project, MILESTONE);
        String passing = seeds.testCase(project, "UNIT", "Pays case", MILESTONE);
        String failing = seeds.testCase(project, "UNIT", "Ships case", MILESTONE);
        String task = ((SaveResult) batch.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(new BatchOpInput.Save("task",
                Seeds.fieldsOf(Map.of("project_id", project.project(), "title", "itemized", "purpose", "p", "success_condition",
                        "- Pays\n- Ships\n- Audits\n")), REASON, null, 0L, MILESTONE, null))).results().getFirst()).id();
        batch.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(
                new BatchOpInput.TestLink(project.project(), "task", task, "add", null, null, "INCLUDE", "CASE", passing, 1, null,
                        Seeds.REASON),
                new BatchOpInput.TestLink(project.project(), "task", task, "add", null, null, "INCLUDE", "CASE", failing, 2, null,
                        Seeds.REASON)));
        String runId = testSync.results(Seeds.AUTHOR, new TestResultsCommand(UUID.randomUUID().toString(), project.project(), null,
                MILESTONE, "rk-card", "linux", List.of(new ResultInput(passing, "PASS", false, 1, 1L, null, null),
                        new ResultInput(failing, "FAIL", false, 1, 1L, "broken", null)), Seeds.REASON)).runId();
        String commit = "0123456789abcdef0123456789abcdef01234567";
        jdbc.sql("UPDATE test_run SET ci_commit = ? WHERE id = ?").params(commit, runId).update();
        Browser owner = Browser.signedIn(mvc);

        String html = page(owner, "/tasks/detail?id=" + task);

        assertThat(itemRow(html, "Pays")).contains("data-standing=\"MET\"", ">" + passing + "</a>");
        assertThat(itemRow(html, "Ships")).contains("data-standing=\"FAILED\"", ">" + failing + "</a>");
        assertThat(itemRow(html, "Audits")).contains("data-standing=\"NO_CASE\"");
        assertThat(html).containsPattern("href=\"#tests-card-met-cases\"[^>]*>1 ")
                .containsPattern("href=\"#tests-card-unmet-cases\"[^>]*>1 ")
                .containsPattern("id=\"tests-card-status\" href=\"#tests-card-unmet-cases\"");
        String unmet = html.substring(html.indexOf("id=\"tests-card-unmet-cases\""), html.indexOf("id=\"tests-card-met-cases\""));
        String met = html.substring(html.indexOf("id=\"tests-card-met-cases\""));
        met = met.substring(0, met.indexOf("</div>"));
        assertThat(unmet).contains(">" + failing + "</a>").doesNotContain(">" + passing + "</a>");
        assertThat(met).contains(">" + passing + "</a>").doesNotContain(">" + failing + "</a>");

        assertThat(page(owner, "/tests/" + passing)).containsSubsequence("id=\"case-last-result\"", commit, runId, "</p>");
        assertThat(page(owner, "/coverage?project=" + project.project() + "&milestone=" + MILESTONE + "&kind=task&record=" + task
                + "&list=CASES")).containsSubsequence("data-coverage-entry", commit, "</li>");
    }

    /** The row of the items table of the tests card whose item reads {@code text}. */
    private static String itemRow(String html, String text) {
        return Pattern.compile("<tr\\b.*?</tr>", Pattern.DOTALL).matcher(html).results().map(MatchResult::group)
                .filter(row -> row.contains(">" + text + "</td>")).findFirst().orElseThrow();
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
