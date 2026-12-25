// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.EnrolmentCodes;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.write.ConsoleTransitionService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.database.repository.CriterionRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.testing.TestOwners;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * the owner changes the state of an issue, specification, task or criterion on its detail page. The change goes
 * through the same rules as the review tools; the history keeps the owner and the reason; a request that is not the
 * signed-in owner's, or has no token, or has no reason, changes nothing.
 */
@VeridgerKind("INT")
@AdminTest
class ItemStatusTest {

    private static final String REASON = "the owner decided this at the console";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private Seeds seeds;

    @Autowired
    private TransitionService transitions;

    @Autowired
    private ReviewService reviews;

    @Autowired
    private RecordDeliverableService deliverables;

    @Autowired
    private ConsoleTransitionService console;

    @Autowired
    private GrantService grants;

    @Autowired
    private HistoryRepository history;

    @Autowired
    private IssueRepository issues;

    @Autowired
    private SpecRepository specs;

    @Autowired
    private TaskRepository tasks;

    @Autowired
    private CriterionRepository criteria;

    @Autowired
    private EnrolmentCodes enrolmentCodes;

    /** An issue the author resolved (version 2). */
    private String resolvedIssue(Seeded project) {
        String id = seeds.issue(project, "Issue for the console");
        deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(UUID.randomUUID().toString(), "issue",
                id, "code_change", "0123456789abcdef0123456789abcdef01234567", Seeds.REASON, "repo/console",
                "the fix", null, null, null, true, seeds.archivedAttachment(), null, 1L));
        return id;
    }

    private String completed(String entity, String id) {
        transitions.transition(Seeds.AUTHOR, new TransitionCommand(UUID.randomUUID().toString(), entity, id, 1L,
                "COMPLETED", Seeds.REASON, "https://ci.example/1", null, null, seeds.archivedAttachment()));
        return id;
    }

    private HistoryEntry last(HistoryEntity entity, String id) {
        return history.findByEntityAndEntityIdOrderById(entity, id).getLast();
    }

    /** Sends the form of the status panel with {@code fields} and the fresh operation key the panel carries. */
    private ResultActions post(Browser browser, String page, String uri,
            String... fields) throws Exception {
        MultiValueMap<String, String> form = Form.of(fields);
        form.add("operationKey", UUID.randomUUID().toString());
        return browser.perform(browser.form(uri, form, browser.csrfOf(page)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7720")
    @Test
    @DisplayName("the detail page of an issue offers the allowed states, and the owner verifies it with a reason")
    void ownerVerifiesAnIssue() throws Exception {
        Seeded project = seeds.project();
        String id = resolvedIssue(project);
        Browser browser = Browser.signedIn(mvc);

        String page = browser.perform(browser.get("/issues/" + id)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertThat(page).contains("id=\"status-change\"").contains("value=\"VERIFIED\"").contains("value=\"OPEN\"")
                .contains("value=\"DISPUTED\"").doesNotContain("value=\"MERGED\"").doesNotContain("value=\"RESOLVED\"");

        post(browser, "/issues/" + id, "/issues/" + id + "/status", "version", "2", "to", "VERIFIED", "reason", REASON)
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/issues/" + id));

        assertThat(issues.findById(IssueId.of(id)).orElseThrow().status().name()).isEqualTo("VERIFIED");
        HistoryEntry row = last(HistoryEntity.ISSUE, id);
        assertThat(row.toState()).isEqualTo("VERIFIED");
        assertThat(row.login()).isEqualTo("ledger_reviewer");
        assertThat(row.authorId().value()).isEqualTo("user:owner");
        assertThat(row.reason()).isEqualTo(REASON);
        assertThat(row.evidenceUri()).startsWith("admin-console:");
        String after = browser.perform(browser.get("/issues/" + id)).andReturn().getResponse().getContentAsString();
        assertThat(after).contains("The state was changed.").contains("Reopen as");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7721")
    @Test
    @DisplayName("the same verification by the agent session that did the work, over MCP, is refused as before")
    void agentSessionKeepsTheRule() {
        Seeded project = seeds.project();
        String id = resolvedIssue(project);
        grants.grant(new GrantCommand(Seeds.AUTHOR, project.project(), List.of("verify"), null, null),
                TestOwners.OWNER);

        LedgerException refused = catchThrowableOfType(LedgerException.class,
                () -> reviews.review(Seeds.AUTHOR, new TransitionCommand(UUID.randomUUID().toString(), "issue", id, 2L,
                        "VERIFIED", Seeds.REASON, "https://ci.example/review", null, null,
                        seeds.archivedAttachment())));

        assertThat(refused.code()).isEqualTo(TransitionCode.SAME_SESSION);
        assertThat(issues.findById(IssueId.of(id)).orElseThrow().status().name()).isEqualTo("RESOLVED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7722")
    @Test
    @DisplayName("the owner changes a specification, a task and a criterion")
    void ownerChangesTheOthers() throws Exception {
        Seeded project = seeds.project();
        String spec = completed("spec", seeds.spec(project, "Spec for the console"));
        String task = completed("task", seeds.task(project, "Task for the console"));
        String criterion = seeds.criterion(project, "1", "milestone", "G1");
        Browser browser = Browser.signedIn(mvc);

        post(browser, "/specs/detail?id=" + spec, "/specs/status", "id", spec, "version", "2", "to", "VERIFIED",
                "reason", REASON).andExpect(status().is3xxRedirection());
        post(browser, "/tasks/detail?id=" + task, "/tasks/status", "id", task, "version", "2", "to", "VERIFIED",
                "reason", REASON).andExpect(status().is3xxRedirection());
        post(browser, "/criteria/detail?id=" + criterion, "/criteria/status", "id", criterion, "version", "1", "to",
                "MET", "reason", REASON).andExpect(status().is3xxRedirection());

        assertThat(specs.findById(SpecId.of(spec)).orElseThrow().status().name()).isEqualTo("VERIFIED");
        assertThat(tasks.findById(TaskId.of(task)).orElseThrow().state().name()).isEqualTo("VERIFIED");
        assertThat(criteria.findById(CriterionId.of(criterion)).orElseThrow().state().name()).isEqualTo("MET");
        assertThat(last(HistoryEntity.SPEC, spec).login()).isEqualTo("ledger_reviewer");
        assertThat(last(HistoryEntity.TASK, task).reason()).isEqualTo(REASON);
        assertThat(last(HistoryEntity.CRITERION, criterion).authorId().value()).isEqualTo("user:owner");
        for (String path : List.of("/specs/detail?id=" + spec, "/tasks/detail?id=" + task,
                "/criteria/detail?id=" + criterion)) {
            assertThat(browser.perform(browser.get(path)).andExpect(status().isOk()).andReturn().getResponse()
                    .getContentAsString()).contains("id=\"status-change\"").contains("Reopen as");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7723")
    @Test
    @DisplayName("the owner opens a verified issue again, and the worker can write to it afterwards")
    void ownerReopens() throws Exception {
        Seeded project = seeds.project();
        String id = resolvedIssue(project);
        console.change(OwnerIdentity.of("token:owner"), UUID.randomUUID().toString(), "issue",
                id, 2L, "VERIFIED", REASON);
        RecordDeliverableCommand more = new RecordDeliverableCommand(UUID.randomUUID().toString(), "issue", id,
                "code_change", "fedcba9876543210fedcba9876543210fedcba98", Seeds.REASON, "repo/console", "more",
                null, null, null, Boolean.FALSE, seeds.archivedAttachment());
        LedgerException refused = catchThrowableOfType(LedgerException.class,
                () -> deliverables.recordDeliverable(Seeds.AUTHOR, more));
        assertThat(refused.code()).isEqualTo(TransitionCode.VERIFIED_ENTITY);
        Browser browser = Browser.signedIn(mvc);

        post(browser, "/issues/" + id, "/issues/" + id + "/status", "version", "3", "to", "OPEN", "reason", REASON)
                .andExpect(status().is3xxRedirection());

        assertThat(issues.findById(IssueId.of(id)).orElseThrow().status().name()).isEqualTo("OPEN");
        HistoryEntry row = last(HistoryEntity.ISSUE, id);
        assertThat(row.fromState()).isEqualTo("VERIFIED");
        assertThat(row.toState()).isEqualTo("OPEN");
        assertThat(row.reason()).isEqualTo(REASON);
        deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(UUID.randomUUID().toString(),
                "issue", id, "code_change", "fedcba9876543210fedcba9876543210fedcba98", Seeds.REASON, "repo/console",
                "more", null, null, null, Boolean.FALSE, seeds.archivedAttachment()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7724")
    @Test
    @DisplayName("a refused move shows the reason on the page and changes nothing: no reason, a stale version, a move the rules refuse")
    void refusalsShowTheReason() throws Exception {
        Seeded project = seeds.project();
        String id = resolvedIssue(project);
        String open = seeds.issue(project, "Never resolved");
        Browser browser = Browser.signedIn(mvc);

        String noReason = post(browser, "/issues/" + id, "/issues/" + id + "/status", "version", "2", "to", "VERIFIED")
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(noReason).contains("id=\"status-change\"").contains("alert-danger");
        assertThat(noReason.split("role=\"alert\">", -1)).as("one alert tells the refused move").hasSize(2);
        String stale = post(browser, "/issues/" + id, "/issues/" + id + "/status", "version", "1", "to", "VERIFIED",
                "reason", REASON).andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();
        assertThat(stale).contains("alert-danger").contains(REASON);
        String refused = post(browser, "/issues/" + open, "/issues/" + open + "/status", "version", "1", "to",
                "VERIFIED", "reason", REASON).andReturn().getResponse().getContentAsString();
        assertThat(refused).contains("alert-danger");

        assertThat(issues.findById(IssueId.of(id)).orElseThrow().status().name()).isEqualTo("RESOLVED");
        assertThat(issues.findById(IssueId.of(open)).orElseThrow().status().name()).isEqualTo("OPEN");
        assertThat(history.findByEntityAndEntityIdOrderById(HistoryEntity.ISSUE, id)).hasSize(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7725")
    @Test
    @DisplayName("a refusal on the page of a specification, a task or a criterion shows the panel again with the reason of the owner")
    void refusalsOnTheOtherPages() throws Exception {
        Seeded project = seeds.project();
        String spec = seeds.spec(project, "Spec refused");
        String task = seeds.task(project, "Task refused");
        String criterion = seeds.criterion(project, "2", "milestone", "G2");
        Browser browser = Browser.signedIn(mvc);

        for (String[] page : new String[][] {{"/specs", spec, "spec"}, {"/tasks", task, "task"},
            {"/criteria", criterion, "criterion"}}) {
            String uri = page[0] + "/detail?id=" + page[1];
            String html = post(browser, uri, page[0] + "/status", "id", page[1], "version", "1", "to", "COMPLETED",
                    "reason", "too short").andExpect(status().isBadRequest()).andReturn().getResponse()
                    .getContentAsString();
            assertThat(html).contains("id=\"status-change\"").contains("alert-danger").contains("too short");
            assertThat(history.findByEntityAndEntityIdOrderById(HistoryEntity.valueOf(page[2].toUpperCase()), page[1]))
                    .hasSize(1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7726")
    @Test
    @DisplayName("without a sign-in, with the code session of the enrolment, or without the CSRF token the move is refused")
    void notTheSignedInOwner() throws Exception {
        Seeded project = seeds.project();
        String id = resolvedIssue(project);
        String uri = "/issues/" + id + "/status";

        Browser anonymous = new Browser(mvc);
        String token = anonymous.csrfOf("/login");
        anonymous.perform(anonymous.form(uri, Form.of("version", "2", "to", "VERIFIED", "reason", REASON), token)
                .accept(MediaType.APPLICATION_JSON)).andExpect(status().isUnauthorized());

        Browser enrolling = new Browser(mvc);
        enrolling.signInWithCode(enrolmentCodes.issue()).andExpect(status().is3xxRedirection());
        enrolling.perform(enrolling.form(uri, Form.of("version", "2", "to", "VERIFIED", "reason", REASON),
                enrolling.csrfOf("/passkeys")).accept(MediaType.APPLICATION_JSON)).andExpect(status().isForbidden());

        Browser owner = Browser.signedIn(mvc);
        owner.perform(owner.form(uri, Form.of("version", "2", "to", "VERIFIED", "reason", REASON), null)
                .accept(MediaType.APPLICATION_JSON)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_REJECTED"));
        owner.perform(owner.form(uri, Form.of("version", "2", "to", "VERIFIED", "reason", REASON), "wrong-token")
                .accept(MediaType.APPLICATION_JSON)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_REJECTED"));

        assertThat(issues.findById(IssueId.of(id)).orElseThrow().status().name()).isEqualTo("RESOLVED");
        assertThat(history.findByEntityAndEntityIdOrderById(HistoryEntity.ISSUE, id)).hasSize(2);
    }
}
