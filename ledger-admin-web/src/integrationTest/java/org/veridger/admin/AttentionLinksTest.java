// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.testing.Refusals.refusal;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.console.Links;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.domain.error.ValidationReason;

/**
 * ADM-PRN-10: the rows of the attention list of the overview go to the page of their kind, and the kind decides it as an enum, not
 * by comparing text: an issue to {@code /issues/<id>}, a task to {@code /tasks/detail?id=<id>} (the id of a task is a query
 * parameter because it may contain a {@code /}), a specification to {@code /specs/detail?id=<id>}.
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class AttentionLinksTest {

    private final MockMvc mvc;

    private final Seeds seeds;

    private final TransitionService transitions;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7587")
    @Test
    @DisplayName("ADM-PRN-10: the overview gives each attention row the entity kind and the id that decide its page: an issue as an issue, a task as a task")
    void theOverviewLinksTheRowsByTheKindOfTheirEntity() throws Exception {
        Seeded project = seeds.project();
        String issue = seeds.issue(project, "attention issue without an owner");
        String task = seeds.task(project, "attention task done and not verified");
        transitions.transition(Seeds.AUTHOR, new TransitionCommand(UUID.randomUUID().toString(), "task", task, 1L,
                "COMPLETED", Seeds.REASON, "https://ci.example/attention", null, null, seeds.archivedAttachment(),
                null, null, null, null, null));
        Browser browser = Browser.signedIn(mvc);

        Page overview = browser.page("/?project=" + project.project());

        assertThat(overview.entry("/console/attentionItems", "/id", issue).path("entity").asString()).isEqualTo("issue");
        assertThat(overview.entry("/console/attentionItems", "/id", task).path("entity").asString()).isEqualTo("task");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7588")
    @Test
    @DisplayName("ADM-PRN-10: the page of an item is decided by the entity kind: issue, spec and task have their pages; a text that is no kind is refused, a kind without a page gets no link")
    void thePageIsDecidedByTheKind() {
        Links links = new Links();

        assertThat(links.historyItemHref("issue", "P-I-0001")).isEqualTo("/issues/P-I-0001");
        assertThat(links.historyItemHref("spec", "P-S-0001")).isEqualTo("/specs/detail?id=P-S-0001");
        assertThat(links.historyItemHref("task", "P-T-0001")).isEqualTo("/tasks/detail?id=P-T-0001");
        assertThatThrownBy(() -> links.historyItemHref("defect", "P-I-0001"))
                .satisfies(refusal("entity", ValidationReason.UNKNOWN_VALUE, "defect"));
        assertThat(links.historyItemHref("milestone", "M-1")).isNull();
    }
}
