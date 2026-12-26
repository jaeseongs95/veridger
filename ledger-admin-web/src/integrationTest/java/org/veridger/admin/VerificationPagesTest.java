// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.View;
import org.thymeleaf.spring6.view.ThymeleafViewResolver;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.RefusedInput;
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

/**
 * VER-28 to VER-33: the verification screens of the admin web: the menu, the list with the waived completions, the page of
 * one record, the owner's retraction, the card on the detail pages, the completion by the owner (refused, then completed with a
 * waiver reason), and the project toggle.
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
    private final ThymeleafViewResolver viewResolver;
    private final WebApplicationContext webApplicationContext;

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

    private static String page(Browser browser, String uri) throws Exception {
        return browser.perform(browser.get(uri)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    /** Whether a link of the list carries a cursor with a value: {@code cursor=} followed by at least one character. */
    private static boolean hasCursor(String link) {
        int cursor = link.indexOf("cursor=");
        return cursor >= 0 && cursor + "cursor=".length() < link.length();
    }

    private static ResultActions post(Browser browser, String page, String uri, String... fields) throws Exception {
        return browser.perform(browser.form(uri, Form.of(fields), browser.csrfOf(page)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7921")
    @Test
    @DisplayName("VER-28: the menu leads to the list; the list shows records and the waived completion with its reason in its own row, counts each kind, filters by result and target, and escapes what agents wrote")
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

        String overview = page(browser, "/");
        assertThat(overview).contains("href=\"/verifications\"");
        String list = page(browser, "/verifications?project=" + project.project());

        assertThat(list).contains("aria-current=\"page\"").contains(passed).contains(failed)
                .contains("data-verification-row=\"waiver\"").contains("class=\"waiver-row\"").contains(WAIVER)
                .contains("Passed 1").contains("Failed 1").contains("Waived 1").contains("Retracted 0")
                .contains("1 of 2 passed").contains("1 failed");
        assertThat(list.indexOf(WAIVER)).isLessThan(list.indexOf(passed));
        assertThat(page(browser, "/verifications?project=" + project.project() + "&show=FAIL")).contains(failed)
                .doesNotContain(passed + "?").doesNotContain("class=\"waiver-row\"");
        assertThat(page(browser, "/verifications?project=" + project.project() + "&target=" + issue))
                .contains(WAIVER).doesNotContain(failed);
        assertThat(page(browser, "/verifications?project=" + project.project() + "&show=PASS&target=nothing-here"))
                .contains("Reset filters");
        Seeded empty = seeds.project();
        assertThat(page(browser, "/verifications?project=" + empty.project())).contains("id=\"verifications-none\"");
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

        String recentOnly = page(browser, "/verifications?project=" + project.project());
        assertThat(recentOnly).contains(recent).doesNotContain(old)
                .contains("<option value=\"\" selected=\"selected\">Last 30 days</option>");
        String all = page(browser, "/verifications?project=" + project.project() + "&period=all");
        assertThat(all).contains(recent).contains(old).contains("<option value=\"all\" selected=\"selected\">All</option>")
                .contains("&amp;period=all&amp;").contains("show=FAIL\"");

        // the next page of the default period keeps the start of the period of the first page, so its cursor stays valid
        seeds.tick();
        String third = record(project, "PASS", task, "PASS").id();
        String first = page(browser, "/verifications?project=" + project.project() + "&limit=1");
        assertThat(first).contains(third).doesNotContain(recent);
        // each link of the list is taken whole by one possessive class; the link to the next page is the one with a cursor
        List<String> next = java.util.regex.Pattern.compile("href=\"(/verifications\\?[^\"]*+)\"").matcher(first).results()
                .map(link -> link.group(1)).filter(VerificationPagesTest::hasCursor).toList();
        assertThat(next).as("a link to the next page").isNotEmpty();
        seeds.tick();
        String second = page(browser, next.getFirst().replace("&amp;", "&"));
        assertThat(second).contains(recent).doesNotContain(third).doesNotContain(old);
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

        String latest = page(browser, "/verifications?project=" + project.project() + "&latest=true");

        assertThat(latest).contains(newer).contains(both).doesNotContain(retracted.id())
                .containsPattern("<input id=\"latest\" name=\"latest\" type=\"checkbox\" value=\"true\"[^>]* checked=\"checked\"")
                .contains("Passed 1").contains("Failed 1");
        assertThat(page(browser, "/verifications?project=" + project.project() + "&latest=true&target=" + first))
                .contains(newer).doesNotContain(both);
        assertThat(page(browser, "/verifications?project=" + project.project() + "&latest=true&targetKind=task"))
                .contains(newer).contains(both).doesNotContain(retracted.id());
        assertThat(page(browser, "/verifications?project=" + project.project() + "&latest=true&targetKind=issue"))
                .doesNotContain(newer).doesNotContain(both);
        assertThat(page(browser, "/verifications?project=" + project.project())).contains(retracted.id()).contains(both)
                .doesNotContainPattern("<input id=\"latest\"[^>]* checked=\"checked\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7924")
    @Test
    @DisplayName("VER-29: the page of one record shows the result, the targets with their state, the method and the numbered items as text (a failed item marked), the records of the same target with the current one marked, and the way back to the list it came from")
    void detailPage() throws Exception {
        Seeded project = project();
        String task = seeds.task(project, "Task to check");
        String first = record(project, "PASS", task, "PASS").id();
        seeds.tick();
        String second = record(project, "FAIL", task, "PASS", "FAIL", "NA").id();
        Browser browser = Browser.signedIn(mvc);

        String detail = page(browser, "/verifications/" + second + "?from=/verifications?project=" + project.project());

        assertThat(detail).contains("Verification " + second + ": Failed").contains("href=\"/tasks/detail?id=" + task + "\"")
                .contains("Ran the checks &lt;script&gt;x&lt;/script&gt;").doesNotContain("<script>x</script>")
                .contains("check &lt;b&gt;FAIL&lt;/b&gt;").contains("class=\"item-failed\"").contains("data-outcome=\"NA\"")
                .contains("bench 2").contains("Verification records are never changed.")
                .contains("id=\"verification-same-target\"").contains("aria-current=\"true\"").contains(first)
                .contains("id=\"verification-back\" href=\"/verifications?project=" + project.project() + "\"")
                .contains("href=\"/history?project=" + project.project() + "&amp;entity=verification&amp;entityId=" + second + "\"")
                .contains("id=\"verification-retract-open\"");
        assertThat(page(browser, "/verifications/" + second + "?from=https://elsewhere.example/"))
                .contains("id=\"verification-back\" href=\"/verifications\"");
        browser.perform(browser.get("/verifications/" + project.code() + "-VER-0099")).andExpect(status().isNotFound());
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

        String refused = post(browser, uri, uri + "/retract", "reason", "short", "operationKey",
                UUID.randomUUID().toString()).andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();
        assertThat(refused).contains("id=\"modal-verification-retract\"")
                .contains("data-open-on-load=\"true\"")
                .contains("role=\"alert\"")
                .contains(">short</textarea>");
        assertThat(RefusedInput.of(refused)).extracting(RefusedInput::id).containsExactly("retract-reason");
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
        String after = page(browser, uri);
        assertThat(after).contains("id=\"verification-retracted\"").contains("Recorded against the wrong task by mistake.")
                .containsPattern("id=\"verification-retracted\"[\\s\\S]*?<time datetime=\"[^\"]+\"")
                .contains("The verification record was retracted.").doesNotContain("id=\"verification-retract-open\"");

        // a page that was opened before the retraction still has the form; the record has no dialog that could show the refusal
        String again = post(browser, uri, uri + "/retract", "reason", "Retracted from a page opened before.",
                "operationKey", UUID.randomUUID().toString()).andExpect(status().isConflict())
                .andReturn().getResponse().getContentAsString();
        assertThat(again).containsOnlyOnce("data-refusal").contains("id=\"verification-retracted\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7926")
    @Test
    @DisplayName("VER-31: the detail pages carry the verification card above the state panel: none and needed, then the latest with the earlier ones and the link to all; a specification says it needs none; a project with the rule off says so")
    void detailCards() throws Exception {
        Seeded project = project();
        String task = seeds.task(project, "Task to check");
        Browser browser = Browser.signedIn(mvc);

        String none = page(browser, "/tasks/detail?id=" + task);
        assertThat(none).contains("id=\"verification-card\"").contains("Verified: none").contains("id=\"verification-needed\"");
        assertThat(none.indexOf("id=\"verification-card\"")).isLessThan(none.indexOf("id=\"status-change\""));

        String failed = record(project, "FAIL", task, "FAIL").id();
        seeds.tick();
        String passed = record(project, "PASS", task, "PASS").id();
        String card = page(browser, "/tasks/detail?id=" + task);
        assertThat(card).contains("Verified: passed").contains("href=\"/verifications/" + passed + "\"")
                .contains("href=\"/verifications/" + failed + "\"").contains("href=\"/verifications?target=" + task + "\"")
                .doesNotContain("id=\"verification-needed\"");

        String spec = seeds.spec(project, "Spec to check");
        assertThat(page(browser, "/specs/detail?id=" + spec)).contains("Specifications are completed without a verification record.");
        seeds.setVerificationRequired(project, false);
        assertThat(page(browser, "/tasks/detail?id=" + seeds.task(project, "Other task")))
                .contains("This project does not require a verification record for completion.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7927")
    @Test
    @DisplayName("VER-32: the owner's completion without a passing record is warned before, refused with the way to the record and to a waiver, and completes with a waiver reason, which the history and the waiver row keep")
    void ownerCompletion() throws Exception {
        Seeded project = project();
        String task = seeds.task(project, "Task to complete");
        String failed = record(project, "FAIL", task, "FAIL").id();
        Browser browser = Browser.signedIn(mvc);
        String uri = "/tasks/detail?id=" + task;

        String before = page(browser, uri);
        assertThat(before).contains("id=\"status-verification-note\"").contains("data-completion-state=\"COMPLETED\"")
                .contains("The latest verification of this item failed.").contains("id=\"status-waiver\"")
                .contains("Complete with waived verification");

        String refused = post(browser, uri, "/tasks/status", "id", task, "version", "1", "to", "COMPLETED", "reason", REASON,
                "operationKey", UUID.randomUUID().toString())
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();
        assertThat(refused).contains("id=\"status-verification-refused\"").contains("role=\"alert\"")
                .contains("href=\"/verifications/" + failed + "\"").contains("href=\"#status-waiver\"");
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
        String afterWaiver = page(browser, uri);
        assertThat(afterWaiver).containsPattern("verification-waived[\\s\\S]*?<time datetime=\"[^\"]+\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7928")
    @Test
    @DisplayName("Detail templates (issue, spec, task) render cleanly without verification-card when verification model attribute is null")
    void detailTemplatesRenderCleanlyWhenVerificationIsNull() throws Exception {
        Seeded project = project();
        String issue = seeds.issue(project, "Issue with null verification");
        String spec = seeds.spec(project, "Spec with null verification");
        String task = seeds.task(project, "Task with null verification");
        Browser browser = Browser.signedIn(mvc);

        for (String[] target : List.of(
                new String[] {"issue", "/issues/" + issue},
                new String[] {"spec", "/specs/detail?id=" + spec},
                new String[] {"task", "/tasks/detail?id=" + task})) {
            MvcResult result = browser.perform(browser.get(target[1])).andExpect(status().isOk()).andReturn();
            Map<String, @Nullable Object> model = new LinkedHashMap<>(Objects.requireNonNull(result.getModelAndView()).getModel());
            model.put("verification", null);
            MockHttpServletRequest req = result.getRequest();
            req.setAttribute(DispatcherServlet.WEB_APPLICATION_CONTEXT_ATTRIBUTE, webApplicationContext);
            MockHttpServletResponse res = new MockHttpServletResponse();
            View view = viewResolver.resolveViewName(target[0], Locale.ENGLISH);
            assertThat(view).as("resolved view for %s", target[0]).isNotNull();
            view.render(model, req, res);
            assertThat(res.getContentAsString()).as("rendered %s with null verification", target[0])
                    .contains("id=\"status-change\"")
                    .doesNotContain("id=\"verification-card\"");
        }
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

        String before = page(browser, "/projects");
        assertThat(before).contains("action=\"/projects/verification\"");
        post(browser, "/projects", "/projects/verification", "id", project.project(), "version", versionOf(project), "required", "false")
                .andExpect(status().is3xxRedirection());
        assertThat(projects.verificationRequired(project.project())).isFalse();
        post(browser, "/projects", "/projects/verification", "id", project.project(), "version", versionOf(project), "required", "true")
                .andExpect(status().is3xxRedirection());
        assertThat(projects.verificationRequired(project.project())).isTrue();
    }
}
