// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.application.write.RecordVerificationCommand.ItemInput;
import org.veridger.application.write.RecordVerificationCommand.TargetInput;
import org.veridger.application.write.RecordVerificationService;
import org.veridger.application.write.WriteResult.RecordVerificationResult;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.TaskId;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;

/**
 * VER-28 to VER-33: what the server tells the verification pages of the admin web: the list with the waived completions, the
 * page of one record, the owner's retraction, the card on the detail pages, the completion by the owner (refused, then completed
 * with a waiver reason), and the project toggle.
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class VerificationPagesTest {

    private static final String REASON = "the owner decided this at the console";
    private static final String WAIVER = "The printer of the check is broken until next week.";

    private final MockMvc mvc;
    private final Seeds seeds;
    private final RecordVerificationService records;
    private final RecordDeliverableService deliverables;
    private final GrantService grants;
    private final VerificationRepository verifications;
    private final HistoryRepository history;
    private final IssueRepository issues;
    private final TaskRepository tasks;
    private final ProjectService projects;

    private Seeded project() {
        Seeded project = seeds.project();
        seeds.requireVerification(project);
        grants.grant(new GrantCommand(Seeds.AUTHOR, project.project(), List.of("verification_record"), null, null),
                TestOwners.OWNER);
        return project;
    }

    /** Records a verification of the task {@code id} with one item per outcome. */
    private RecordVerificationResult record(Seeded project, String result, String id, String... outcomes) {
        List<ItemInput> items = java.util.Arrays.stream(outcomes)
                .map(outcome -> new ItemInput("check <b>" + outcome + "</b>", "ran it", "it works", "it " + outcome, outcome))
                .toList();
        return records.recordVerification(Seeds.AUTHOR, new RecordVerificationCommand(UUID.randomUUID().toString(),
                project.project(), List.of(new TargetInput("task", id)), "Ran the checks <script>x</script>", items, result,
                Seeds.REASON, null, "bench 2", null));
    }

    /** An open issue with a deliverable recorded without completing it. */
    private String deliveredIssue(Seeded project) {
        String id = seeds.issue(project, "Issue to verify");
        deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(UUID.randomUUID().toString(), "issue", id,
                "code_change", "0123456789abcdef0123456789abcdef01234567", Seeds.REASON, "repo/console", "the fix", null,
                null, null, false, seeds.archivedAttachment()));
        return id;
    }

    /** The ids of the records of a list page; a waived completion has none. */
    private static List<String> ids(Page list) {
        return list.at("/page/items").valueStream().filter(row -> !row.at("/id").isNull()).map(row -> row.at("/id").asString())
                .toList();
    }

    /** The reasons of the waived completions of a list page. */
    private static List<String> waived(Page list) {
        return list.at("/page/items").valueStream().filter(row -> "waiver".equals(row.at("/kind").asString()))
                .map(row -> row.at("/reason").asString()).toList();
    }

    private static ResultActions post(Browser browser, String page, String uri, String... fields) throws Exception {
        return browser.perform(browser.form(uri, Form.of(fields), browser.csrfOf(page)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7921")
    @Test
    @DisplayName("VER-28: the list gets records and the waived completion with its reason in its own row, counts each kind, filters "
            + "by result and target, and passes on what agents wrote as data")
    void listShowsRecordsAndWaivers() throws Exception {
        Seeded project = project();
        String task = seeds.task(project, "Task to check");
        String failed = record(project, "FAIL", task, "PASS", "FAIL").id();
        seeds.tick();
        String passed = record(project, "PASS", task, "PASS", "NA").id();
        seeds.tick();
        String issue = deliveredIssue(project);
        Browser browser = Browser.signedIn(mvc);
        post(browser, "/issues/" + issue, "/issues/" + issue + "/status", "version",
                Long.toString(issues.findById(IssueId.of(issue)).orElseThrow().version()), "to", "RESOLVED", "reason", REASON,
                "verificationWaivedReason", WAIVER, "operationKey", UUID.randomUUID().toString())
                .andExpect(status().is3xxRedirection());

        Page list = browser.page("/verifications?project=" + project.project());

        assertThat(list.component()).isEqualTo("verifications");
        // the waived completion is the newest row
        assertThat(list.text("/page/items/0/kind")).isEqualTo("waiver");
        assertThat(waived(list)).containsExactly(WAIVER);
        assertThat(ids(list)).containsExactly(passed, failed);
        assertThat(list.at("/counts/passed").asInt()).isEqualTo(1);
        assertThat(list.at("/counts/failed").asInt()).isEqualTo(1);
        assertThat(list.at("/counts/waived").asInt()).isEqualTo(1);
        assertThat(list.at("/counts/retracted").asInt()).isZero();
        JsonNode failedRow = list.entry("/page/items", "/id", failed);
        assertThat(failedRow.at("/passed").asInt()).isEqualTo(1);
        assertThat(failedRow.at("/failed").asInt()).isEqualTo(1);
        assertThat(failedRow.at("/items").asInt()).isEqualTo(2);
        Page failures = browser.page("/verifications?project=" + project.project() + "&show=FAIL");
        assertThat(ids(failures)).containsExactly(failed);
        assertThat(waived(failures)).isEmpty();
        Page ofIssue = browser.page("/verifications?project=" + project.project() + "&target=" + issue);
        assertThat(waived(ofIssue)).containsExactly(WAIVER);
        assertThat(ids(ofIssue)).isEmpty();
        Page nothing = browser.page("/verifications?project=" + project.project() + "&show=PASS&target=nothing-here");
        assertThat(nothing.at("/page/items").size()).isZero();
        assertThat(nothing.flag("/narrowed")).isTrue();
        assertThat(nothing.flag("/hasFilters")).isTrue();
        Seeded empty = seeds.project();
        Page none = browser.page("/verifications?project=" + empty.project());
        assertThat(none.at("/page/items").size()).isZero();
        assertThat(none.flag("/narrowed")).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7922")
    @Test
    @DisplayName("VER-40: the list shows the last 30 days by default and every record with the period 'all'; the count links keep the period")
    void listCoversTheLastThirtyDaysByDefault() throws Exception {
        Seeded project = project();
        String task = seeds.task(project, "Task checked twice");
        String old = record(project, "FAIL", task, "FAIL").id();
        seeds.advance(java.time.Duration.ofDays(30).plusSeconds(1));
        String recent = record(project, "PASS", task, "PASS").id();
        Browser browser = Browser.signedIn(mvc);

        Page recentOnly = browser.page("/verifications?project=" + project.project());
        assertThat(ids(recentOnly)).containsExactly(recent);
        assertThat(recentOnly.text("/filter/period")).isNull();
        Page all = browser.page("/verifications?project=" + project.project() + "&period=all");
        assertThat(ids(all)).containsExactly(recent, old);
        assertThat(all.text("/filter/period")).isEqualTo("all");
        assertThat(all.text("/listHref")).contains("period=all");

        // the next page of the default period keeps the start of the period of the first page, so its cursor stays valid
        seeds.tick();
        String third = record(project, "PASS", task, "PASS").id();
        Page first = browser.page("/verifications?project=" + project.project() + "&limit=1");
        assertThat(ids(first)).containsExactly(third);
        String next = first.text("/paging/nextHref");
        assertThat(next).as("a link to the next page").isNotNull();
        seeds.tick();
        assertThat(ids(browser.page(Objects.requireNonNull(next)))).containsExactly(recent);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7923")
    @Test
    @DisplayName("VER-41: 'latest per target only' keeps the latest standing record of each target: an older record and a retracted newer one of the same task go, a record that is the latest of another target stays")
    void latestPerTarget() throws Exception {
        Seeded project = project();
        String first = seeds.task(project, "First task");
        String second = seeds.task(project, "Second task");
        String both = records.recordVerification(Seeds.AUTHOR, new RecordVerificationCommand(UUID.randomUUID().toString(),
                project.project(), List.of(new TargetInput("task", first), new TargetInput("task", second)), "Checked both",
                List.of(new ItemInput("both tasks", "read", "fine", "fine", "PASS")), "PASS", Seeds.REASON, null, null, null))
                .id();
        seeds.tick();
        String newer = record(project, "FAIL", first, "FAIL").id();
        seeds.tick();
        RecordVerificationResult retracted = record(project, "PASS", first, "PASS");
        Browser browser = Browser.signedIn(mvc);
        post(browser, "/verifications/" + retracted.id(), "/verifications/" + retracted.id() + "/retract", "reason", REASON,
                "operationKey",
                UUID.randomUUID().toString()).andExpect(status().is3xxRedirection());

        Page latest = browser.page("/verifications?project=" + project.project() + "&latest=true");

        assertThat(ids(latest)).containsExactly(newer, both);
        assertThat(latest.flag("/filter/latest")).isTrue();
        assertThat(latest.at("/counts/passed").asInt()).isEqualTo(1);
        assertThat(latest.at("/counts/failed").asInt()).isEqualTo(1);
        assertThat(ids(browser.page("/verifications?project=" + project.project() + "&latest=true&target=" + first)))
                .containsExactly(newer);
        assertThat(ids(browser.page("/verifications?project=" + project.project() + "&latest=true&targetKind=task")))
                .containsExactly(newer, both);
        assertThat(ids(browser.page("/verifications?project=" + project.project() + "&latest=true&targetKind=issue"))).isEmpty();
        Page every = browser.page("/verifications?project=" + project.project());
        assertThat(ids(every)).contains(retracted.id(), both);
        assertThat(every.flag("/filter/latest")).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7924")
    @Test
    @DisplayName("VER-29: the page of one record gets the result, the targets with their state, the method and the numbered items as "
            + "written, the records of the same target, the history of the record and the way back to the list it came from")
    void detailPage() throws Exception {
        Seeded project = project();
        String task = seeds.task(project, "Task to check");
        String first = record(project, "PASS", task, "PASS").id();
        seeds.tick();
        String second = record(project, "FAIL", task, "PASS", "FAIL", "NA").id();
        Browser browser = Browser.signedIn(mvc);

        Page detail = Page.of(browser.perform(browser.get("/verifications/{id}?from={from}", second,
                "/verifications?project=" + project.project())).andExpect(status().isOk()));

        assertThat(detail.component()).isEqualTo("verification");
        assertThat(detail.text("/verificationDetail/id")).isEqualTo(second);
        assertThat(detail.text("/verificationDetail/result")).isEqualTo("FAIL");
        assertThat(detail.text("/verificationDetail/targets/0/id")).isEqualTo(task);
        assertThat(detail.text("/verificationDetail/targets/0/entity")).isEqualTo("task");
        assertThat(detail.text("/verificationDetail/targets/0/state")).isNotBlank();
        assertThat(detail.text("/verificationDetail/methodSummary")).isEqualTo("Ran the checks <script>x</script>");
        assertThat(detail.texts("/verificationDetail/items", "/what"))
                .containsExactly("check <b>PASS</b>", "check <b>FAIL</b>", "check <b>NA</b>");
        assertThat(detail.texts("/verificationDetail/items", "/outcome")).containsExactly("PASS", "FAIL", "NA");
        assertThat(detail.text("/verificationDetail/environment")).isEqualTo("bench 2");
        assertThat(detail.texts("/sameTarget", "/id")).containsExactly(second, first);
        assertThat(detail.text("/backHref")).isEqualTo("/verifications?project=" + project.project());
        assertThat(detail.text("/verificationDetail/historyId")).isNotNull();
        assertThat(detail.text("/verificationDetail/retraction")).isNull();
        assertThat(browser.page("/verifications/" + second + "?from=https://elsewhere.example/").text("/backHref"))
                .isEqualTo("/verifications");
        browser.perform(browser.get("/verifications/" + project.code() + "-VER-0099")).andExpect(status().isNotFound());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10669")
    @Test
    @DisplayName("the page of one record gets every record of the same target, also more than a hundred, newest first")
    void detailPageListsEveryRecordOfTheTarget() throws Exception {
        Seeded project = project();
        String task = seeds.task(project, "Task checked many times");
        List<String> newestFirst = new java.util.ArrayList<>();
        for (int i = 0; i < 101; i++) {
            seeds.tick();
            newestFirst.addFirst(record(project, "PASS", task, "PASS").id());
        }

        Page detail = Browser.signedIn(mvc).page("/verifications/" + newestFirst.getFirst());

        assertThat(detail.texts("/sameTarget", "/id")).containsExactlyElementsOf(newestFirst);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7925")
    @Test
    @DisplayName("VER-30: the owner retracts a record with a reason: it reads retracted with the reason, offers no second retraction, and the history keeps the correction by the owner; a short reason is refused and changes nothing, and a second retraction is told to be refused")
    void ownerRetracts() throws Exception {
        Seeded project = project();
        String task = seeds.task(project, "Task to check");
        RecordVerificationResult recorded = record(project, "PASS", task, "PASS");
        Browser browser = Browser.signedIn(mvc);
        String uri = "/verifications/" + recorded.id();

        Page refused = Page.of(post(browser, uri, uri + "/retract", "reason", "short", "operationKey",
                UUID.randomUUID().toString()).andExpect(status().isBadRequest()));
        assertThat(refused.component()).isEqualTo("verification");
        assertThat(refused.flag("/retractFailed")).isTrue();
        assertThat(refused.text("/retractReason")).isEqualTo("short");
        assertThat(refused.fieldErrors()).containsOnlyKeys("reason");
        assertThat(verifications.retraction(recorded.id())).isEmpty();
        post(browser, uri, uri + "/retract", "reason", "Recorded against the wrong task by mistake.",
                "operationKey", UUID.randomUUID().toString())
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl(uri));

        VerificationRepository.Retraction retraction = verifications.retraction(recorded.id()).orElseThrow();
        assertThat(retraction.reason()).isEqualTo("Recorded against the wrong task by mistake.");
        assertThat(retraction.retractedBy()).isEqualTo("user:owner");
        HistoryEntry row = history.findById(retraction.historyId()).orElseThrow();
        assertThat(row.entity()).isEqualTo(HistoryEntity.VERIFICATION);
        assertThat(row.correctsId()).isEqualTo(recorded.historyId());
        Page after = browser.page(uri);
        assertThat(after.flash()).isEqualTo("verification.retract.done");
        assertThat(after.text("/verificationDetail/retraction/reason")).isEqualTo("Recorded against the wrong task by mistake.");
        assertThat(after.text("/verificationDetail/retraction/retractedAt")).isNotNull();

        // a page that was opened before the retraction still has the form; the record has no dialog that could show the refusal
        Page again = Page.of(post(browser, uri, uri + "/retract", "reason", "Retracted from a page opened before.",
                "operationKey", UUID.randomUUID().toString()).andExpect(status().isConflict()));
        assertThat(again.refusal()).isNotBlank();
        assertThat(again.flag("/retractFailed")).isTrue();
        assertThat(again.text("/verificationDetail/retraction/reason")).isEqualTo("Recorded against the wrong task by mistake.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7926")
    @Test
    @DisplayName("VER-31: the detail pages get the verification of their item: none and needed, then the latest with the earlier ones; "
            + "a specification needs none, and a project with the rule off says so")
    void detailCards() throws Exception {
        Seeded project = project();
        String task = seeds.task(project, "Task to check");
        Browser browser = Browser.signedIn(mvc);

        Page none = browser.page("/tasks/detail?id=" + task);
        assertThat(none.flag("/verification/required")).isTrue();
        assertThat(none.flag("/verification/enforced")).isTrue();
        assertThat(none.text("/verification/latest")).isNull();
        assertThat(none.at("/verification/total").asInt()).isZero();

        String failed = record(project, "FAIL", task, "FAIL").id();
        seeds.tick();
        String passed = record(project, "PASS", task, "PASS").id();
        Page card = browser.page("/tasks/detail?id=" + task);
        assertThat(card.text("/verification/latest/id")).isEqualTo(passed);
        assertThat(card.flag("/verification/isPassed")).isTrue();
        assertThat(card.texts("/verification/recent", "/id")).contains(failed);
        assertThat(card.at("/verification/total").asInt()).isEqualTo(2);

        String spec = seeds.spec(project, "Spec to check");
        assertThat(browser.page("/specs/detail?id=" + spec).flag("/verification/enforced")).isFalse();
        seeds.setVerificationRequired(project, false);
        assertThat(browser.page("/tasks/detail?id=" + seeds.task(project, "Other task")).flag("/verification/required"))
                .isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7927")
    @Test
    @DisplayName("VER-32: the owner's completion without a passing record is warned before, refused with the latest record to open, "
            + "and completes with a waiver reason, which the history and the waiver row keep")
    void ownerCompletion() throws Exception {
        Seeded project = project();
        String task = seeds.task(project, "Task to complete");
        String failed = record(project, "FAIL", task, "FAIL").id();
        Browser browser = Browser.signedIn(mvc);
        String uri = "/tasks/detail?id=" + task;

        Page before = browser.page(uri);
        assertThat(before.text("/statusChoices/completion")).isEqualTo("COMPLETED");
        assertThat(before.text("/statusChoices/verificationGap")).isEqualTo("LATEST_FAILED");

        Page refused = Page.of(post(browser, uri, "/tasks/status", "id", task, "version", "1", "to", "COMPLETED", "reason", REASON,
                "operationKey", UUID.randomUUID().toString()).andExpect(status().isConflict()));
        assertThat(refused.text("/formErrorCode")).isEqualTo("VERIFICATION_REQUIRED");
        assertThat(refused.refusal()).isNotBlank();
        assertThat(refused.flag("/statusFormFailed")).isTrue();
        assertThat(refused.text("/verification/latest/id")).isEqualTo(failed);
        assertThat(tasks.findById(TaskId.of(task)).orElseThrow().state().name()).isEqualTo("PLANNED");

        post(browser, uri, "/tasks/status", "id", task, "version", "1", "to", "COMPLETED", "reason", REASON,
                "verificationWaivedReason", WAIVER, "operationKey", UUID.randomUUID().toString())
                .andExpect(status().is3xxRedirection());

        assertThat(tasks.findById(TaskId.of(task)).orElseThrow().state().name()).isEqualTo("COMPLETED");
        HistoryEntry row = history.findByEntityAndEntityIdOrderById(HistoryEntity.TASK, task).getLast();
        assertThat(row.toState()).isEqualTo("COMPLETED");
        long historyId = Objects.requireNonNull(row.id(), "row.id");
        assertThat(verifications.waiver(historyId).orElseThrow().reason()).isEqualTo(WAIVER);
        assertThat(verifications.waiver(historyId).orElseThrow().waivedBy()).isEqualTo("user:owner");
        Page afterWaiver = browser.page(uri);
        assertThat(afterWaiver.text("/verification/waivers/0/reason")).isEqualTo(WAIVER);
        assertThat(afterWaiver.text("/verification/waivers/0/waivedAt")).isNotNull();
    }

    private String versionOf(Seeded project) {
        return projects.list().stream().filter(listed -> project.project().equals(listed.id().value())).findFirst()
                .map(listed -> Long.toString(listed.version())).orElseThrow();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7929")
    @Test
    @DisplayName("VER-33: the projects page turns the rule of a project off and on; the change is kept and audited")
    void projectToggle() throws Exception {
        Seeded project = project();
        Browser browser = Browser.signedIn(mvc);

        assertThat(browser.page("/projects").entry("/projects", "/id", project.project()).at("/verificationRequired")
                .booleanValue(false)).isTrue();
        post(browser, "/projects", "/projects/verification", "id", project.project(), "version", versionOf(project), "required", "false")
                .andExpect(status().is3xxRedirection());
        assertThat(projects.verificationRequired(project.project())).isFalse();
        post(browser, "/projects", "/projects/verification", "id", project.project(), "version", versionOf(project), "required", "true")
                .andExpect(status().is3xxRedirection());
        assertThat(projects.verificationRequired(project.project())).isTrue();
    }
}
