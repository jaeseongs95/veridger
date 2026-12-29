// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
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
    @DisplayName("ADM-PRN-10: the overview links the attention row of an issue to /issues/<id> and the one of a task to /tasks/detail?id=<id>")
    void theOverviewLinksTheRowsByTheKindOfTheirEntity() throws Exception {
        Seeded project = seeds.project();
        String issue = seeds.issue(project, "attention issue without an owner");
        String task = seeds.task(project, "attention task done and not verified");
        transitions.transition(Seeds.AUTHOR, new TransitionCommand(UUID.randomUUID().toString(), "task", task, 1L,
                "COMPLETED", Seeds.REASON, "https://ci.example/attention", null, null, seeds.archivedAttachment(),
                null, null, null, null, null));
        Browser browser = Browser.signedIn(mvc);

        String html = browser.perform(browser.get("/?project=" + project.project())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("href=\"/issues/" + issue + "\"").contains("href=\"/tasks/detail?id=" + task + "\"")
                .doesNotContain("href=\"/defects/");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7588")
    @Test
    @DisplayName("ADM-PRN-10: the page of an item is decided by the entity kind: issue, spec and task have their pages; a text that is no kind is refused, a kind without a page is a programming error")
    void thePageIsDecidedByTheKind() {
        Links links = new Links();

        assertThat(links.itemPage("issue")).isEqualTo("/issues/{id}");
        assertThat(links.itemPage("spec")).isEqualTo("/specs/detail");
        assertThat(links.itemPage("task")).isEqualTo("/tasks/detail");
        assertThatThrownBy(() -> links.itemPage("defect")).satisfies(refusal("entity", ValidationReason.UNKNOWN_VALUE, "defect"));
        assertThatThrownBy(() -> links.itemPage("issue_case")).isInstanceOf(IllegalArgumentException.class);
    }
}
