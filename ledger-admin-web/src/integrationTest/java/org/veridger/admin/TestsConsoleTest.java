// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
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
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Page;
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
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.application.write.RecordVerificationCommand.ItemInput;
import org.veridger.application.write.RecordVerificationCommand.TargetInput;
import org.veridger.application.write.RecordVerificationService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.PartInput;
import org.veridger.application.write.TestResultsCommand.ResultInput;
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
import tools.jackson.databind.JsonNode;

/**
 * End-to-end MockMvc tests of what the server tells the "Tests" console: removed plan routes (404), project-owned test case
 * registration/editing/multi-milestone linking,
 * prior_id 302 redirect, bulk-link/carry-over operations, FAILED_IMPORT ingest
 * diagnostics, the tests card of the detail pages with the refusal and waiver of the test gate, and the ko/en locales.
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
    @DisplayName("Tests and verifications have pages of their own; a project without test cases is told so, one with them is "
            + "not, and the removed pages are gone")
    void disabledAndEnabledNavigationAndLocales() throws Exception {
        Seeded off = seeds.project();
        Seeded on = testsProject(true);
        Browser owner = Browser.signedIn(mvc);

        assertThat(owner.page("/verifications?project=" + on.project()).component()).isEqualTo("verifications");

        for (String path : List.of("/tests", "/tests/new")) {
            assertThat(owner.page(path + "?project=" + off.project()).flag("/testsEnabled")).as(path).isFalse();
        }

        Page enabled = owner.page("/tests?project=" + on.project());
        assertThat(enabled.component()).isEqualTo("tests-cases");
        assertThat(enabled.flag("/testsEnabled")).isTrue();
        Page korean = Page.of(owner.perform(owner.get("/tests?project=" + on.project()).header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()));
        assertThat(korean.text("/app/locale")).isEqualTo("ko");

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
    @DisplayName("Test case registration (manual + automated), texts passed on as written, editing, multi-milestone linking, filters, and "
            + "keyset paging")
    void catalogRegistrationEditMilestoneLinksFiltersAndXssEscaping() throws Exception {
        Seeded project = testsProject(false);
        String ms1 = addMilestone(project, MILESTONE);
        String ms2 = addMilestone(project, MILESTONE_NEXT);
        Browser owner = Browser.signedIn(mvc);
        String xssInputs = "amount = <script>alert(1)</script>";
        String xssTitle = "Display <img src=x onerror=alert(2)>";
        String mdPurpose = "Verify **purpose** line 1\nline 2 with <script>alert(3)</script>";

        for (String name : List.of("smoke", "security")) {
            jdbc.inTransaction(() -> tags.insert(new TestTagRepository.Tag(project.project(), name.toUpperCase(Locale.ROOT), name,
                    TestTagState.ACTIVE, 0,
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

        // The page gets every text as it was written; the component shows it as Markdown that runs no markup
        Page detail = owner.page(caseUrl);
        assertThat(detail.text("/testCase/title")).isEqualTo(xssTitle);
        assertThat(detail.text("/testCase/purpose")).isEqualTo(mdPurpose);
        assertThat(detail.text("/testCase/inputs")).isEqualTo(xssInputs);
        assertThat(detail.text("/testCase/expectedResult")).isEqualTo("Saved **cleanly**");
        assertThat(detail.text("/testCase/postconditions")).isEqualTo("The draft is gone");
        assertThat(detail.text("/testCase/environment")).isEqualTo("Desktop browser");
        assertThat(detail.texts("/testCase/tags", "")).contains("security");
        assertThat(detail.texts("/testCase/milestones", "/milestoneName")).containsExactly(MILESTONE);
        // the edit form, the unlink form of the linked milestone and the two link forms each carry an operation key
        List<String> keys = new ArrayList<>(List.of(Objects.requireNonNull(detail.text("/editForm/operationKey")),
                Objects.requireNonNull(detail.text("/milestoneLinkOperationKey")),
                Objects.requireNonNull(detail.text("/specLinkOperationKey"))));
        detail.at("/milestoneUnlinkOperationKeys").forEach(key -> keys.add(key.asString()));
        assertThat(keys).hasSize(4).doesNotHaveDuplicates().allMatch(key -> UUID.fromString(key).toString().equals(key));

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
        Page afterLink = owner.page(caseUrl);
        assertThat(afterLink.text("/testCase/title")).isEqualTo("Updated title");
        assertThat(afterLink.text("/testCase/purpose")).isEqualTo("Updated purpose for QA audit");
        assertThat(afterLink.texts("/testCase/milestones", "/milestoneName")).containsExactlyInAnyOrder(MILESTONE, MILESTONE_NEXT);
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
        assertThat(owner.page("/tests?project=" + project.project() + "&limit=1").text("/paging/nextHref")).isNotNull();

        assertThat(owner.page("/tests?project=" + project.project() + "&kind=MANUAL&q=Manual").texts("/page/items", "/title"))
                .containsExactly("Manual checkout flow");

        // Unknown case id returns 404
        owner.perform(owner.get("/tests/" + project.code() + "-TC-UNIT-9999")).andExpect(status().isNotFound());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7379")
    @Test
    @DisplayName("The page of a milestone links every active case and carries cases over from another milestone, on an active milestone "
            + "and for the owner alone")
    void aMilestoneTakesTheCases() throws Exception {
        Seeded project = testsProject(true);
        String emptyMsId = addMilestone(project, "empty-ms");
        String msId = addMilestone(project, MILESTONE);
        String targetMsId = addMilestone(project, MILESTONE_NEXT);
        Browser owner = Browser.signedIn(mvc);

        // Empty milestone
        Page emptyWs = owner.page("/milestones/workspace?project=" + project.project()
                + "&kind=test_case&milestoneId=" + emptyMsId);
        assertThat(emptyWs.at("/cases").size()).isZero();
        assertThat(emptyWs.text("/milestone/status")).isEqualTo("ACTIVE");
        assertThat(emptyWs.text("/linkCasesKey")).isNotBlank();

        // Two cases of MILESTONE
        seeds.testCase(project, "UNIT", "Module one check", MILESTONE);
        seeds.testCase(project, "UNIT", "Module two check", MILESTONE);

        // The page gets the unmet cases and what both actions need; its own milestone is no source
        String workspace = "/milestones/workspace?project=" + project.project() + "&kind=test_case&milestoneId=";
        Page ws = owner.page(workspace + msId);
        assertThat(ws.entry("/views", "/token", "unmet").at("/count").asInt()).isEqualTo(2);
        assertThat(ws.texts("/cases", "/title")).containsExactlyInAnyOrder("Module one check", "Module two check");
        assertThat(ws.text("/linkCasesKey")).isNotBlank();
        assertThat(ws.text("/carryOverKey")).isNotBlank();
        assertThat(ws.texts("/caseSources", "/id")).contains(targetMsId).doesNotContain(msId);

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

        // A closed milestone is told as closed, so its page offers neither action
        // its linked cases have no result, so the console would refuse to close it: the fixture sets the status itself
        jdbc.inTransaction(() -> {
            milestoneRows.updateStatus(project.project(), emptyMsId, MilestoneStatus.CLOSED);
        });
        Page closed = owner.page(workspace + emptyMsId);
        assertThat(closed.text("/milestone/status")).isEqualTo("CLOSED");
        assertThat(closed.texts("/cases", "/title")).contains("Module one check");

        // Unknown run returns 404
        owner.perform(owner.get("/tests/runs/" + project.code() + "-TR-9999")).andExpect(status().isNotFound());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7888")
    @Test
    @DisplayName("Runs list and detail get CI metadata, FAILED_IMPORT diagnostics, and unmetOnly/outcome/q filters")
    void runsFailedImportCiMetadataAndResultFilters() throws Exception {
        Seeded project = testsProject(true);
        String msId = addMilestone(project, MILESTONE);
        String passing = seeds.testCase(project, "UNIT", "Run OK", MILESTONE);
        String failing = seeds.testCase(project, "UNIT", "Run Bad", MILESTONE);

        var pubRun = testSync.results(Seeds.AUTHOR, TestResultsCommand.of(UUID.randomUUID().toString(),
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
        jdbc.inTransaction(() -> ingests.insert(TestIngestRepository.Ingest.of(UUID.randomUUID().toString(), project.project(), msId,
                failedId,
                "1".repeat(64), 128L, TestIngestFormat.JUNIT_XML, "2", TestIngestState.FAILED, 17L,
                "Malformed XML <tag>", Seeds.AUTHOR, now, now.plusSeconds(3600))));

        Browser owner = Browser.signedIn(mvc);
        String runList = "/milestones/workspace?kind=test_run&project=" + project.project() + "&milestoneId=" + msId;
        Page runsPage = owner.page(runList);
        assertThat(runsPage.texts("/runs", "/id")).contains(pubRun.runId(), failedId);
        JsonNode failedRow = runsPage.entry("/runs", "/id", failedId);
        assertThat(failedRow.at("/ciRef").asString()).isEqualTo("refs/heads/main");
        assertThat(failedRow.at("/ciCommit").asString()).isEqualTo("deadbeef1234");
        assertThat(failedRow.at("/ingestError/errorLine").asInt()).isEqualTo(17);
        assertThat(failedRow.at("/ingestError/errorText").asString()).isEqualTo("Malformed XML <tag>");

        // FAILED_IMPORT detail gets the error as written
        Page failedDetail = owner.page("/tests/runs/" + failedId);
        assertThat(failedDetail.text("/run/state")).isEqualTo("FAILED_IMPORT");
        assertThat(failedDetail.text("/run/ciSubject")).isEqualTo("repo:org/app:ref:refs/heads/main");
        assertThat(failedDetail.at("/run/ingestError/errorLine").asInt()).isEqualTo(17);
        assertThat(failedDetail.text("/run/ingestError/errorText")).isEqualTo("Malformed XML <tag>");

        // Published run detail supports unmetOnly=true, outcome, and q filters
        Page unmetDetail = owner.page("/tests/runs/" + pubRun.runId() + "?unmetOnly=true&outcome=FAIL&q=bad");
        assertThat(unmetDetail.texts("/resultsPage/items", "/title")).containsExactly("Run Bad");
        assertThat(unmetDetail.text("/resultsPage/items/0/message")).isEqualTo("expected <b>ok</b>");

        // Runs list filters by state and source
        assertThat(owner.page(runList + "&runState=FAILED_IMPORT&runSource=CI").texts("/runs", "/id")).containsExactly(failedId);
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

        Page shown = owner.page(specPage);
        assertThat(shown.flag("/statusChoices/testsBlocked")).isTrue();
        assertThat(shown.texts("/completionHolds", "/names")).containsExactly(MILESTONE);
        owner.perform(owner.form("/specs/status", Form.of("id", spec, "version", "1", "to", "COMPLETED", "reason", REASON,
                "testsWaivedReason", "A document that no test can check", "operationKey", UUID.randomUUID().toString()),
                shown.csrf())).andExpect(status().is3xxRedirection());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7889")
    @Test
    @DisplayName("Issue, task, and spec detail pages get the tests card; completion with unmet scoped tests refuses without "
            + "testsWaivedReason and succeeds with it")
    void detailTestsCardAndTestGateWaiver() throws Exception {
        Seeded project = testsProject(true);
        String msId = addMilestone(project, MILESTONE);
        String gateCase = seeds.testCase(project, "UNIT", "Gate case 1", MILESTONE);

        String issue = seeds.issue(project, "Issue with test gate");
        String task = seeds.task(project, "Task with test gate");
        String spec = seeds.spec(project, "Spec with tests enabled");
        milestones.changeItemLink(project.project(), msId, HistoryEntity.ISSUE, issue, true);
        milestones.changeItemLink(project.project(), msId, HistoryEntity.TASK, task, true);
        deliverables.recordDeliverable(Seeds.AUTHOR, RecordDeliverableCommand.of(UUID.randomUUID().toString(), "issue",
                issue, "code_change", "0123456789abcdef0123456789abcdef01234567", Seeds.REASON, "repo/fix", "fix",
                null, null, null, false, seeds.archivedAttachment()));

        batch.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(
                new BatchOpInput.TestLink(project.project(), "issue", issue, "add", null, null, "INCLUDE", "CASE",
                        gateCase, null, null, Seeds.REASON),
                new BatchOpInput.TestLink(project.project(), "task", task, "add", null, null, "INCLUDE", "CASE",
                        gateCase, null, null, Seeds.REASON)));

        Browser owner = Browser.signedIn(mvc);
        // A specification holds no test scope
        assertThat(owner.page("/specs/detail?id=" + spec).flag("/testsCard/supported")).isFalse();

        // The task card holds the unmet scope, and its status panel asks for a test waiver
        String taskPage = "/tasks/detail?id=" + task;
        Page before = owner.page(taskPage);
        assertThat(before.flag("/testsCard/hasScope")).isTrue();
        assertThat(before.texts("/testsCard/unmetPreview", "/caseId")).containsExactly(gateCase);
        assertThat(before.texts("/testsCard/unmetPreview", "/title")).containsExactly("Gate case 1");
        assertThat(before.flag("/statusChoices/testsBlocked")).isTrue();

        // Completing task without testsWaivedReason is refused (409)
        String csrf = before.csrf();
        Page refused = Page.of(owner.perform(owner.form("/tasks/status", Form.of(
                "id", task, "version", "1", "to", "COMPLETED", "reason", REASON,
                "operationKey", UUID.randomUUID().toString()), csrf))
                .andExpect(status().isConflict()));
        assertThat(refused.text("/formErrorCode")).isEqualTo("TESTS_INCOMPLETE");

        // Completing task with testsWaivedReason succeeds and shows recorded waiver on tests-card
        String waiverText = "Hardware test rig offline until Monday";
        owner.perform(owner.form("/tasks/status", Form.of(
                "id", task, "version", "1", "to", "COMPLETED", "reason", REASON, "testsWaivedReason", waiverText,
                "operationKey", UUID.randomUUID().toString()), csrf))
                .andExpect(status().is3xxRedirection());
        Page afterTask = owner.page(taskPage);
        assertThat(afterTask.texts("/testsCard/completionWaivers", "/reason")).containsExactly(waiverText);

        // Regression: Links routes project-level test_case history rows to /tests?project=<id>, case IDs to /tests/<id>
        assertThat(links.historyItemHref("test_case", project.project()))
                .isEqualTo("/tests?project=" + project.project());
        assertThat(links.historyItemHref("test_case", project.code() + "-TC-UNIT-0001"))
                .isEqualTo("/tests/" + project.code() + "-TC-UNIT-0001");
        assertThat(links.historyItemHref("test_case", project.code() + "-TC-000001"))
                .isEqualTo("/tests/" + project.code() + "-TC-000001");

        // Regression: /tests and /tests/new offer every project for a switch
        Seeded secondProject = testsProject(false);
        assertThat(owner.page("/tests?project=" + project.project()).texts("/choice/projects", "/id"))
                .contains(secondProject.project());
        assertThat(owner.page("/tests/new?project=" + project.project()).texts("/enabledProjects", "/id"))
                .contains(secondProject.project());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10358")
    @Test
    @DisplayName("the page of an issue or a task lists the cases that a reviewer asked back, and the owner takes one back there for a "
            + "reason; a refusal keeps what was typed")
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

            Page shown = owner.page(page);
            JsonNode asked = shown.entry("/testsCard/asked", "/caseId", gone);
            assertThat(asked.at("/historyId").asLong()).isEqualTo(returned);
            assertThat(asked.at("/met").asBoolean(true)).isFalse();

            Page refused = Page.of(owner.perform(owner.form(action, withdraw(returned, gone, "too short"), shown.csrf()))
                    .andExpect(status().isBadRequest()));
            assertThat(refused.fieldErrors()).containsOnlyKeys("reason");
            assertThat(refused.text("/withdrawForm/reason")).isEqualTo("too short");
            assertThat(refused.flag("/withdrawGone")).isFalse();

            owner.perform(owner.form(action, withdraw(returned, gone, REASON), shown.csrf()))
                    .andExpect(status().is3xxRedirection());
            Page after = owner.page(page);
            assertThat(after.flash()).isEqualTo("testsCard.asked.withdrawn");
            assertThat(after.at("/testsCard/asked").size()).isZero();

            // the request is gone: a second page that still showed it is told so
            Page late = Page.of(owner.perform(owner.form(action, withdraw(returned, gone, REASON), after.csrf()))
                    .andExpect(status().isBadRequest()));
            assertThat(late.refusal()).isNotBlank();
            assertThat(late.flag("/withdrawGone")).isTrue();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10687")
    @Test
    @DisplayName("the owner moves the test scope of an issue or a task to another of its milestones; a move to the milestone the "
            + "scope reads is refused")
    void theOwnerMovesATestScope() throws Exception {
        Seeded project = testsProject(false);
        addMilestone(project, MILESTONE);
        addMilestone(project, MILESTONE_NEXT);
        String old = seeds.milestoneId(project, MILESTONE);
        String target = seeds.milestoneId(project, MILESTONE_NEXT);
        String moving = seeds.testCase(project, "UNIT", "Case that stays behind", MILESTONE);
        Browser owner = Browser.signedIn(mvc);
        for (HistoryEntity kind : List.of(HistoryEntity.ISSUE, HistoryEntity.TASK)) {
            boolean issue = kind == HistoryEntity.ISSUE;
            String id = issue ? seeds.issue(project, "Moving issue") : seeds.task(project, "Moving task");
            milestones.changeItemLink(project.project(), old, kind, id, true);
            milestones.changeItemLink(project.project(), target, kind, id, true);
            batch.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(new BatchOpInput.TestLink(project.project(),
                    kind.token(), id, "add", old, null, "INCLUDE", "CASE", moving, null, null, Seeds.REASON)));
            String page = issue ? "/issues/" + id : "/tasks/detail?id=" + id;
            String action = issue ? "/issues/" + id + "/scope/move" : "/tasks/scope/move?id=" + id;

            Page shown = owner.page(page);
            Page refused = Page.of(owner.perform(owner.form(action, moveForm(project, old, shown), shown.csrf()))
                    .andExpect(status().is4xxClientError()));
            assertThat(refused.refusal()).isNotBlank();

            owner.perform(owner.form(action, moveForm(project, target, shown), shown.csrf()))
                    .andExpect(status().is3xxRedirection());
            Page after = owner.page(page);
            assertThat(after.flash()).isEqualTo("testsCard.move.done");
            assertThat(after.text("/testsCard/milestoneId")).isEqualTo(target);
            assertThat(after.at("/testsCard/members").asInt()).isZero();
            assertThat(after.entry("/testsCard/dropped", "/caseId", moving).at("/caseId").asString()).isEqualTo(moving);
        }
    }

    private static MultiValueMap<String, String> moveForm(Seeded project, String milestone, Page shown) {
        return Form.of("projectId", project.project(), "milestoneId", milestone, "reason", REASON, "operationKey",
                Objects.requireNonNull(shown.text("/moveOperationKey"), "the key of the form"));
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
            + "card, the status panel and the refusal; with the gate off nothing is asked")
    void aTaskWithoutATestScopeTellsWhatCompletionTakes() throws Exception {
        Seeded gated = testsProject(true);
        String task = seeds.task(gated, "Task without a test scope");
        Browser owner = Browser.signedIn(mvc);
        String taskPage = "/tasks/detail?id=" + task;

        Page shown = owner.page(taskPage);
        assertThat(shown.flag("/testsCard/hasScope")).isFalse();
        assertThat(shown.flag("/testsCard/gateEnabled")).isTrue();
        assertThat(shown.flag("/testsCard/blocks")).isTrue();
        assertThat(shown.flag("/statusChoices/testsBlocked")).isTrue();
        assertThat(shown.at("/statusChoices/testsMembers").asInt()).isZero();

        Page refused = Page.of(owner.perform(owner.form("/tasks/status", Form.of("id", task, "version", "1", "to", "COMPLETED",
                "reason", REASON, "operationKey", UUID.randomUUID().toString()), shown.csrf()))
                .andExpect(status().isConflict()));
        assertThat(refused.text("/formErrorCode")).isEqualTo("TESTS_INCOMPLETE");
        assertThat(refused.refusal()).contains("cannot be completed yet: it has no test scope");

        String open = seeds.task(testsProject(false), "Task of a project without the gate");
        Page openPage = owner.page("/tasks/detail?id=" + open);
        assertThat(openPage.flag("/testsCard/hasScope")).isFalse();
        assertThat(openPage.flag("/testsCard/gateEnabled")).isFalse();
        assertThat(openPage.flag("/testsCard/blocks")).isFalse();
        assertThat(openPage.flag("/statusChoices/testsBlocked")).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7380")
    @Test
    @DisplayName("Legacy prior_id redirects 302, historical test_plan renders non-link in /history, edit 409 comes back with the version "
            + "that was sent, a tampered projectId is refused, and bulk-link is idempotent")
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
                INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, changes, reason, \
                operation_key, project_id)
                VALUES (:hid, CURRENT_TIMESTAMP, :author, 'ledger_author', 'DECLARED', 'TEST_PLAN', :eid, 'CREATE', '{}', 'historical \
                plan record', :opk, :pid)
                """).param("hid", jdbc.inTransaction(() -> ids.next(org.veridger.database.repository.Counter.HISTORY))).param("eid", planId)
                .param("author", Seeds.AUTHOR).param("opk", UUID.randomUUID().toString())
                .param("pid", project.project()).update();
        Page history = owner.page("/history?entity=test_plan");
        JsonNode planRow = history.entry("/page/items", "/entityId", planId);
        assertThat(history.at("/itemHrefs/" + planRow.at("/id").asString()).isMissingNode()).isTrue();
        assertThat(history.at("/itemHrefs").valueStream().map(JsonNode::asString))
                .noneMatch(href -> href.startsWith("/tests/plans") || href.startsWith("/tests/revisions"));
        Page caseHistory = owner.page("/history?project=" + project.project() + "&entity=test_case");
        assertThat(caseHistory.at("/itemHrefs").valueStream().map(JsonNode::asString)).contains("/tests/" + canonicalId);

        // 3. Edit 409 optimistic-lock conflict comes back with the typed values AND the expectedVersion that it sent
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
        Page conflict = Page.of(owner.perform(owner.form(caseLocation + "/edit", staleEdit, editCsrf)
                .header("X-Veridger-Page", caseLocation)).andExpect(status().isConflict()));
        assertThat(conflict.component()).isEqualTo("tests-case");
        assertThat(conflict.flag("/editFormFailed")).isTrue();
        assertThat(conflict.flag("/formOutdated")).isTrue();
        assertThat(conflict.url()).isEqualTo(caseLocation);
        assertThat(conflict.text("/editForm/title")).isEqualTo("Stale edit preserving user text");
        assertThat(conflict.at("/editForm/expectedVersion").asInt()).isZero();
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
        assertThat(page(owner, specPage).at("/spec/testCases").size()).isZero();

        String tested = seeds.testCase(project, "UNIT", "Stored once", MILESTONE);
        String untested = seeds.testCase(project, "UNIT", "Stored after a retry", MILESTONE);
        seeds.syncSuite(project, "backend", new TestInput("org.example.PayTest#once", "UNIT", List.of(tested), "junit",
                "src/test/java/org/example/PayTest.java", false));
        testSync.results(Seeds.AUTHOR, TestResultsCommand.of(UUID.randomUUID().toString(), project.project(), null,
                MILESTONE, "rk-spec", "linux", List.of(new ResultInput(tested, "PASS", false, 1, 5L, null, null)),
                Seeds.REASON));
        for (String id : List.of(tested, untested)) {
            owner.perform(owner.form("/tests/" + id + "/specs", Form.of("specId", spec, "operationKey",
                    UUID.randomUUID().toString()), owner.csrfOf("/tests/" + id)))
                    .andExpect(redirectedUrl("/tests/" + id));
        }

        Page shown = page(owner, specPage);
        JsonNode testedRow = shown.entry("/spec/testCases", "/caseId", tested);
        assertThat(testedRow.at("/title").asString()).isEqualTo("Stored once");
        assertThat(testedRow.at("/withoutTest").asBoolean(true)).isFalse();
        assertThat(testedRow.at("/standings/0/milestone").asString()).isEqualTo(MILESTONE);
        assertThat(testedRow.at("/standings/0/standing").asString()).isEqualTo("MET");
        JsonNode untestedRow = shown.entry("/spec/testCases", "/caseId", untested);
        assertThat(untestedRow.at("/title").asString()).isEqualTo("Stored after a retry");
        assertThat(untestedRow.at("/withoutTest").asBoolean(false)).isTrue();
        assertThat(untestedRow.at("/standings/0/milestone").asString()).isEqualTo(MILESTONE);
        assertThat(untestedRow.at("/standings/0/standing").asString()).isEqualTo("NOT_RUN");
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
        var run = testSync.results(Seeds.AUTHOR, TestResultsCommand.of(UUID.randomUUID().toString(), project.project(), null,
                MILESTONE, "rk-parts", "ci", List.of(
                        new ResultInput(several, "FAIL", false, 1, 9L, null, List.of(
                                new PartInput("linux", "[1] amount=0", "PASS", false, 4L, null),
                                new PartInput("windows", "[1] amount=0", "FAIL", false, 5L, "expected <1>"))),
                        new ResultInput(single, "PASS", false, 1, 3L, null, null)),
                Seeds.REASON));

        Page shown = page(Browser.signedIn(mvc), "/tests/runs/" + run.runId());
        JsonNode many = shown.entry("/resultsPage/items", "/caseId", several);
        assertThat(many.at("/partCount").asInt()).isEqualTo(2);
        assertThat(many.at("/parts").valueStream().map(part -> part.at("/variant").asString()))
                .containsExactlyInAnyOrder("linux", "windows");
        assertThat(many.at("/parts").valueStream().map(part -> part.at("/name").asString())).containsOnly("[1] amount=0");
        assertThat(many.at("/parts").valueStream().map(part -> part.at("/message").asString(""))).contains("expected <1>");
        assertThat(shown.entry("/resultsPage/items", "/caseId", single).at("/parts").size()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10073")
    @Test
    @DisplayName("a case that was taken out before it was met is shown with who did it and why on the page of the issue, of the task and "
            + "of the milestone; a page that lost none says nothing")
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
        assertThat(page(owner, milestonePage).at("/dropped").asInt()).isZero();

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
            JsonNode lost = page(owner, work).entry("/testsCard/dropped", "/caseId", gone);
            assertThat(lost.at("/title").asString()).as(work).isEqualTo("The export keeps its columns");
            assertThat(lost.at("/reason").asString()).as(work).isEqualTo(why);
            assertThat(lost.at("/droppedBy").asString()).as(work).isEqualTo(Seeds.AUTHOR);
        }
        assertThat(page(owner, "/tasks/detail?id=" + untouched).at("/testsCard/dropped").size()).isZero();
        assertThat(page(owner, milestonePage).at("/dropped").asInt()).isEqualTo(1);
        JsonNode row = page(owner, milestonePage + "&view=dropped").entry("/droppedCases", "/caseId", gone);
        assertThat(row.at("/drops").valueStream().map(drop -> drop.at("/ownerId").asString()))
                .containsExactlyInAnyOrder(issue, task);
        assertThat(row.at("/drops").valueStream().map(drop -> drop.at("/reason").asString())).containsOnly(why);
        assertThat(row.at("/drops").valueStream().map(drop -> drop.at("/ownerKind").asString())).doesNotContain("MILESTONE");
        assertThat(page(owner, milestonePage + "&view=dropped&q=nothing-like-it").at("/droppedCases").size()).isZero();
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

        Page shown = page(owner, "/tasks/detail?id=" + task);

        assertThat(shown.texts("/testsCard/retired", "")).containsExactly(retired);
        assertThat(page(owner, "/tasks/detail?id=" + untouched).at("/testsCard/retired").size()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10506")
    @Test
    @DisplayName("the page of a code change gets a skipped test result for a Korean reader, and the page of a verification gets no "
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
        String runId = testSync.results(Seeds.AUTHOR, TestResultsCommand.of(UUID.randomUUID().toString(),
                project.project(), null, MILESTONE, "rk-skip", "linux",
                List.of(new ResultInput(skipped, "SKIP", false, 1, 1L, null, null)),
                Seeds.REASON)).runId();
        String commit = "0123456789abcdef0123456789abcdef01234567";
        jdbc.sql("UPDATE test_run SET ci_commit = ? WHERE id = ?").params(commit, runId).update();
        long deliverable = deliverables.recordDeliverable(Seeds.AUTHOR, RecordDeliverableCommand.of(UUID.randomUUID().toString(),
                "issue", issue, "code_change", commit, Seeds.REASON, "repo/fix", "fix", null, null, null, false,
                seeds.archivedAttachment())).deliverableId();
        seeds.tick();
        String verification = records.recordVerification(Seeds.AUTHOR, new RecordVerificationCommand(UUID.randomUUID().toString(),
                project.project(), List.of(new TargetInput("issue", issue)), "Ran the checks",
                List.of(ItemInput.of("check", "ran it", "it works", "it did not", "FAIL")), "FAIL", Seeds.REASON, null,
                "bench", null)).id();
        Browser owner = Browser.signedIn(mvc);

        // the code change lists every result of the runs on its commit
        Page change = Page.of(owner.perform(owner.get("/deliverables/" + deliverable).header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()));
        assertThat(change.text("/app/locale")).isEqualTo("ko");
        JsonNode result = change.at("/deliverableDetail/evidenceRuns").valueStream()
                .flatMap(run -> run.at("/results").valueStream()).filter(one -> skipped.equals(one.at("/caseId").asString()))
                .findFirst().orElseThrow();
        assertThat(result.at("/outcome").asString()).isEqualTo("SKIP");
        // a skip says nothing about its case, so the verification has no last result to list
        Page detail = page(owner, "/verifications/" + verification);
        assertThat(detail.text("/verificationDetail/id")).isEqualTo(verification);
        assertThat(detail.at("/verificationDetail/targets").valueStream().mapToInt(target -> target.at("/lastResults").size()).sum())
                .isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10314")
    @Test
    @DisplayName("the list of the test cases gets the whole title and the milestones of each case, the newest by the order of the project "
            + "first")
    void theListGetsTheNewestMilestoneFirst() throws Exception {
        Seeded project = testsProject(false);
        String longTitle = "The export keeps its columns ".repeat(8).strip();
        List<String> names = List.of("5.0.0", "9.0.0", "1.0.0", "8.0.0", "2.0.0", "4.0.0");
        List<String> msIds = names.stream().map(name -> addMilestone(project, name)).toList();
        String inAll = seeds.testCase(project, "UNIT", longTitle, names.getFirst());
        String inOne = seeds.testCase(project, "UNIT", "Short title", names.getFirst());
        batch.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), msIds.stream().skip(1).<BatchOpInput>map(id ->
                new BatchOpInput.Link("test_case_milestone", inAll, id, REASON, false)).toList());
        Browser owner = Browser.signedIn(mvc);

        Page shown = page(owner, "/tests?project=" + project.project());
        JsonNode row = shown.entry("/page/items", "/id", inAll);
        assertThat(row.at("/title").asString()).isEqualTo(longTitle);
        assertThat(row.at("/milestones").valueStream().map(one -> one.at("/milestoneName").asString()))
                .containsExactlyElementsOf(names.reversed());
        assertThat(row.at("/milestones/0/milestoneId").asString()).isEqualTo(msIds.getLast());
        assertThat(shown.entry("/page/items", "/id", inOne).at("/milestones").valueStream()
                .map(one -> one.at("/milestoneName").asString())).containsExactly("5.0.0");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10339")
    @Test
    @DisplayName("the list and the edit form get the summary of a test case, and none once the edit form clears it")
    void theListGetsTheSummaryOfACase() throws Exception {
        Seeded project = testsProject(false);
        String longTitle = "The export keeps its columns ".repeat(8).strip();
        Browser owner = Browser.signedIn(mvc);
        String list = "/tests?project=" + project.project();
        String url = Objects.requireNonNull(owner.perform(owner.form("/tests", Form.of("project", project.project(),
                "kind", "UNIT", "title", longTitle, "summary", "Columns of the export", "purpose", "Why",
                "operationKey", UUID.randomUUID().toString()), owner.csrfOf("/tests/new?project=" + project.project())))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl());
        String id = url.substring("/tests/".length());

        JsonNode listed = page(owner, list).entry("/page/items", "/id", id);
        assertThat(listed.at("/summary").asString()).isEqualTo("Columns of the export");
        assertThat(listed.at("/title").asString()).isEqualTo(longTitle);
        Page detail = page(owner, url);
        assertThat(detail.text("/testCase/summary")).isEqualTo("Columns of the export");
        assertThat(detail.text("/editForm/summary")).isEqualTo("Columns of the export");

        owner.perform(owner.form(url + "/edit", Form.of("projectId", project.project(), "expectedVersion", "0",
                "title", longTitle, "summary", "", "purpose", "Why", "state", "ACTIVE",
                "operationKey", UUID.randomUUID().toString()), owner.csrfOf(url))).andExpect(status().is3xxRedirection());
        JsonNode cleared = page(owner, list).entry("/page/items", "/id", id);
        assertThat(cleared.at("/summary").isNull()).isTrue();
        assertThat(cleared.at("/title").asString()).isEqualTo(longTitle);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10422")
    @Test
    @DisplayName("the tests card of a task gets where each item stands and the met and unmet cases, and the page of a case and the "
            + "list of the coverage page get the commit of its last result")
    void theCardGetsItemStandingsAndTheCasesOfItsCounts() throws Exception {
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
        String runId = testSync.results(Seeds.AUTHOR, TestResultsCommand.of(UUID.randomUUID().toString(), project.project(), null,
                MILESTONE, "rk-card", "linux", List.of(new ResultInput(passing, "PASS", false, 1, 1L, null, null),
                        new ResultInput(failing, "FAIL", false, 1, 1L, "broken", null)), Seeds.REASON)).runId();
        String commit = "0123456789abcdef0123456789abcdef01234567";
        jdbc.sql("UPDATE test_run SET ci_commit = ? WHERE id = ?").params(commit, runId).update();
        Browser owner = Browser.signedIn(mvc);

        Page shown = page(owner, "/tasks/detail?id=" + task);

        JsonNode pays = shown.entry("/testsCard/items", "/text", "Pays");
        assertThat(pays.at("/standing").asString()).isEqualTo("MET");
        assertThat(pays.at("/caseIds").valueStream().map(JsonNode::asString)).containsExactly(passing);
        JsonNode ships = shown.entry("/testsCard/items", "/text", "Ships");
        assertThat(ships.at("/standing").asString()).isEqualTo("FAILED");
        assertThat(ships.at("/caseIds").valueStream().map(JsonNode::asString)).containsExactly(failing);
        assertThat(shown.entry("/testsCard/items", "/text", "Audits").at("/standing").asString()).isEqualTo("NO_CASE");
        assertThat(shown.at("/testsCard/met").asInt()).isEqualTo(1);
        assertThat(shown.at("/testsCard/unmet").asInt()).isEqualTo(1);
        assertThat(shown.texts("/testsCard/unmetPreview", "/caseId")).containsExactly(failing);
        assertThat(shown.at("/testsCard/unmetRest").size()).isZero();
        assertThat(shown.texts("/testsCard/metCases", "")).containsExactly(passing);

        Page casePage = page(owner, "/tests/" + passing);
        assertThat(casePage.text("/lastResult/commit")).isEqualTo(commit);
        assertThat(casePage.text("/lastResult/runId")).isEqualTo(runId);
        JsonNode entry = page(owner, "/coverage?project=" + project.project() + "&milestone=" + MILESTONE + "&kind=task&record=" + task
                + "&list=CASES").entry("/entries", "/caseId", passing);
        assertThat(entry.at("/last/commit").asString()).isEqualTo(commit);
    }

    /** The English page at {@code uri}. */
    private static Page page(Browser browser, String uri) throws Exception {
        return Page.of(browser.perform(browser.get(uri).header(HttpHeaders.ACCEPT_LANGUAGE, "en")).andExpect(status().isOk()));
    }
}
