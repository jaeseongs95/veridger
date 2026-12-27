// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.database.repository.IssueRepository;
import org.veridger.domain.value.IssueId;
import org.veridger.testing.TestOwners;

/** The page of the independent review: the work that waits for a reviewer and the work that a reviewer returned, apart. */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class ReviewPagesTest {

    private static final String REVIEWER = "codex:review-page-reviewer";
    private static final String RETURN = "The evidence does not open: send a readable file.";

    private final MockMvc mvc;
    private final Seeds seeds;
    private final GrantService grants;
    private final RecordDeliverableService deliverables;
    private final ReviewService reviews;
    private final IssueRepository issues;

    private long version(String issue) {
        return issues.findById(IssueId.of(issue)).orElseThrow().version();
    }

    private void report(String issue) {
        deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(UUID.randomUUID().toString(), "issue", issue,
                "code_change", "0123456789abcdef0123456789abcdef01234567", Seeds.REASON, "repo/fix", "fix", null, null, null, true,
                seeds.archivedAttachment(), null, version(issue)));
    }

    private void review(String issue, String to, String reason) {
        reviews.review(REVIEWER, new TransitionCommand(UUID.randomUUID().toString(), "issue", issue, version(issue), to, reason,
                null, null, null, seeds.archivedAttachment(REVIEWER), null, null, null));
    }

    private static String page(Browser browser, String uri) throws Exception {
        return browser.perform(browser.get(uri)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10373")
    @Test
    @DisplayName("the menu leads to the review page, which lists the reported work as waiting and the returned work with the reason "
            + "of the reviewer apart, counts both, and drops an item once it is approved or reported again")
    void waitingAndReturnedWorkApart() throws Exception {
        Seeded project = seeds.project();
        grants.grant(new GrantCommand(REVIEWER, project.project(), List.of("read", "verify"), null, null), TestOwners.OWNER);
        String waiting = seeds.issue(project, "Reported issue");
        String returned = seeds.issue(project, "Returned issue");
        report(waiting);
        report(returned);
        review(returned, "OPEN", RETURN);
        Browser owner = Browser.signedIn(mvc);
        String list = "/reviews?project=" + project.project();

        assertThat(page(owner, "/")).contains("href=\"/reviews\"");
        String shown = page(owner, list);
        assertThat(shown).contains("data-review-item=\"" + waiting + "\"", "Waiting for review 1", "Returned 1",
                "href=\"/reviews/guidelines\"").doesNotContain("data-review-item=\"" + returned + "\"");
        String back = page(owner, list + "&show=returned");
        assertThat(back).contains("data-review-item=\"" + returned + "\"", RETURN, "Returned by")
                .doesNotContain("data-review-item=\"" + waiting + "\"");

        review(waiting, "VERIFIED", Seeds.REASON);
        report(returned);
        assertThat(page(owner, list)).contains("data-review-item=\"" + returned + "\"", "Waiting for review 1", "Returned 0")
                .doesNotContain("data-review-item=\"" + waiting + "\"");
        assertThat(page(owner, list + "&show=returned")).contains("id=\"reviews-none\"");
    }
}
