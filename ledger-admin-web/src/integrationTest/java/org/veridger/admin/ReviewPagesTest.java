// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.ReviewWorkRepository;
import org.veridger.database.repository.ReviewWorkRepository.Item;
import org.veridger.database.repository.ReviewWorkRepository.Search;
import org.veridger.domain.rule.ReviewWork;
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
    private final ReviewWorkRepository reviewWork;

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
                null, null, null, seeds.archivedAttachment(REVIEWER), null, null, null, null, null));
    }

    private static List<String> ids(Page list) {
        return list.texts("/page/items", "/id");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10373")
    @Test
    @DisplayName("the review page gets the reported work as waiting and the returned work with the reason of the reviewer apart, "
            + "counts both, and drops an item once it is approved or reported again")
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

        Page shown = owner.page(list);
        assertThat(shown.component()).isEqualTo("reviews");
        assertThat(shown.text("/show")).isEqualTo("waiting");
        assertThat(ids(shown)).containsExactly(waiting);
        assertThat(shown.at("/counts/waiting").asInt()).isEqualTo(1);
        assertThat(shown.at("/counts/returned").asInt()).isEqualTo(1);
        Page back = owner.page(list + "&show=returned");
        assertThat(back.text("/show")).isEqualTo("returned");
        assertThat(ids(back)).containsExactly(returned);
        assertThat(back.text("/page/items/0/reason")).isEqualTo(RETURN);
        assertThat(back.text("/page/items/0/author")).isEqualTo(REVIEWER);

        review(waiting, "VERIFIED", Seeds.REASON);
        report(returned);
        Page later = owner.page(list);
        assertThat(ids(later)).containsExactly(returned);
        assertThat(later.at("/counts/waiting").asInt()).isEqualTo(1);
        assertThat(later.at("/counts/returned").asInt()).isZero();
        assertThat(ids(owner.page(list + "&show=returned"))).isEmpty();
    }

    /** The ids among {@code ids} that the list of {@code work} holds, of one project or of all, in the order of the list. */
    private List<String> listed(ReviewWork work, @Nullable String project, List<String> ids) {
        return reviewWork.page(work, project, Search.NONE, 0L, 100_000).rows().stream().map(Item::id).filter(ids::contains).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10449")
    @Test
    @DisplayName("the lists and counts of the review work hold the items of every project when none is chosen, and only those of "
            + "the chosen project when one is")
    void theListsOfEveryProjectAndOfOne() {
        List<Seeded> projects = List.of(seeds.project(), seeds.project());
        List<String> waiting = new ArrayList<>();
        List<String> returned = new ArrayList<>();
        for (Seeded project : projects) {
            grants.grant(new GrantCommand(REVIEWER, project.project(), List.of("read", "verify"), null, null), TestOwners.OWNER);
            waiting.add(seeds.issue(project, "Reported issue"));
            report(waiting.getLast());
            returned.add(seeds.issue(project, "Returned issue"));
            report(returned.getLast());
            review(returned.getLast(), "OPEN", RETURN);
        }
        List<String> all = Stream.concat(waiting.stream(), returned.stream()).toList();

        assertThat(listed(ReviewWork.WAITING, null, all)).containsExactlyElementsOf(waiting);
        assertThat(listed(ReviewWork.RETURNED, null, all)).containsExactlyElementsOf(returned);
        for (int i = 0; i < projects.size(); i++) {
            String project = projects.get(i).project();
            assertThat(listed(ReviewWork.WAITING, project, all)).containsExactly(waiting.get(i));
            assertThat(listed(ReviewWork.RETURNED, project, all)).containsExactly(returned.get(i));
            assertThat(reviewWork.count(ReviewWork.WAITING, project, Search.NONE)).isOne();
            assertThat(reviewWork.count(ReviewWork.RETURNED, project, Search.NONE)).isOne();
        }
        for (ReviewWork work : ReviewWork.values()) {
            assertThat(reviewWork.count(work, null, Search.NONE)).isEqualTo(reviewWork.page(work, null, Search.NONE, 0L, 100_000).rows().size());
        }
    }
}
