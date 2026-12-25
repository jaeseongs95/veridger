// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.DetailService;
import org.veridger.application.read.DetailService.SpecDetail;
import org.veridger.application.read.GetService;
import org.veridger.application.read.ListService;
import org.veridger.application.read.ListService.SpecsQuery;
import org.veridger.application.read.SearchService;
import org.veridger.application.read.SearchService.SearchQuery;
import org.veridger.application.read.StatsService;
import org.veridger.application.read.StatsService.StatsQuery;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.RecordDeliverableResult;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;

/**
 * Universal specification ({@code spec}) lifecycle: creation, parent hierarchy, deliverable completion, independent
 * reviewer verification, verified-edit lock (F6), cross-project issued-ID lock (SVC-IDS-14), links, list/detail/search/stats.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class SpecLifecycleTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8719")
    @Test
    @DisplayName("SPEC-01: create spec, child spec, link to task & issue & criterion, complete via deliverable, verify by independent reviewer, block verified edit (F6)")
    void spec01_endToEndLifecycleAndGuards(Scenario s) {
        SaveService save = s.bean(SaveService.class);
        TransitionService transition = s.bean(TransitionService.class);
        ReviewService review = s.bean(ReviewService.class);
        RecordDeliverableService deliverables = s.bean(RecordDeliverableService.class);
        LinkService link = s.bean(LinkService.class);

        SaveResult root = s.newSpec("Storyboarding Chapter 1");
        assertThat(root.id()).isEqualTo(s.specId(1));
        assertThat(s.spec(root.id()).status().name()).isEqualTo("PLANNED");

        var childFields = s.specFields("Scene 1A Shot List");
        childFields.put("parent_id", root.id());
        childFields.put("priority", "HIGH");
        SaveResult child = save.save(Scenario.AUTHOR, s.create("spec", null, childFields));

        // Self-parent is refused
        Expect.refused(() -> save.save(Scenario.AUTHOR, s.edit("spec", root.id(), 1,
                Map.of("parent_id", root.id()))), "parent_id", ValidationReason.MUST_NOT_BE_THE_SPEC_ITSELF);

        SaveResult task = s.newTask("Draft scene script");
        SaveResult issue = s.newIssue("Continuity gap in frame 12");
        SaveResult crit = s.newCriterion("1", "M1", "S1");

        link.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "spec_task", child.id(), task.id(),
                Scenario.REASON, null));
        link.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "issue_spec", issue.id(), child.id(),
                Scenario.REASON, null));
        link.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "criterion_spec", crit.id(), child.id(),
                Scenario.REASON, null));

        transition.transition(Scenario.AUTHOR, s.move("spec", child.id(), 1, "ACTIVE", null));

        RecordDeliverableResult recorded = deliverables.recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, s.justRead(new RecordDeliverableCommand(Scenario.uuid(), "spec", child.id(), "document", "docs/scene-1a-v1.pdf",
                        Scenario.REASON, "drive://films/scene1a", "Final shot list PDF", "review-check-1", "passed",
                        null, true))));
        assertThat(recorded.targetState()).isEqualTo("COMPLETED");

        // Author who created & delivered cannot self-verify even if granted verify on reviewer channel
        Expect.fails(() -> review.review(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, s.move("spec", child.id(), 3, "VERIFIED",
                Scenario.EVIDENCE))), TransitionCode.SAME_SESSION);

        // Amend deliverable by a third actor -> that amender is also blocked from self-verifying (VRF-052)
        String amender = s.actorWith("deliverable", "verify");
        deliverables.recordDeliverable(amender, s.withEvidence(amender, s.justRead(new RecordDeliverableCommand(Scenario.uuid(), "spec", child.id(),
                "document", "docs/scene-1a-v1.pdf", Scenario.REASON, null, "Updated shot list PDF", "review-check-2",
                "passed", null, false))));
        Expect.fails(() -> review.review(amender, s.withEvidence(amender, s.move("spec", child.id(), 4, "VERIFIED", Scenario.EVIDENCE))),
                TransitionCode.SAME_SESSION);

        // Independent reviewer verifies cleanly
        review.review(Scenario.REVIEWER, s.withEvidence(Scenario.REVIEWER, s.move("spec", child.id(), 4, "VERIFIED", Scenario.EVIDENCE)));
        assertThat(s.spec(child.id()).status().name()).isEqualTo("VERIFIED");

        // F6: verified spec cannot be edited until reopened by reviewer
        Expect.fails(() -> save.save(Scenario.AUTHOR, s.edit("spec", child.id(), 5,
                Map.of("title", "Unauthorized edit"))), TransitionCode.VERIFIED_ENTITY);

        // Read surfaces: detail, get, list, search, stats
        SpecDetail detail = s.bean(DetailService.class).spec(child.id());
        assertThat(detail.parentId()).isEqualTo(root.id());
        assertThat(detail.tasks()).containsExactly(task.id());
        assertThat(detail.issues()).containsExactly(issue.id());
        assertThat(detail.criteria()).containsExactly(crit.id());
        assertThat(detail.deliverables()).hasSize(1);
        assertThat(s.bean(DetailService.class).spec(root.id()).childSpecs()).containsExactly(child.id());

        assertThat(s.bean(GetService.class).get(List.of(child.id())).items())
                .extracting(GetService.Item::entity).containsExactly("spec");
        assertThat(s.bean(ListService.class).specs(new SpecsQuery(s.projectId(), "VERIFIED", root.id(), "HIGH", null,
                null, null, null)).items()).extracting(ListService.SpecItem::id).containsExactly(child.id());
        assertThat(s.bean(SearchService.class).search(new SearchQuery(s.projectId(), List.of("spec"),
                List.of("Shot List"), null, null, null, null, null, null)).items()).hasSize(1);
        assertThat(s.bean(StatsService.class).stats(new StatsQuery(s.projectId(), null)).specs()).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8720")
    @Test
    @DisplayName("SPEC-02: issued spec IDs of another project prefix are refused on create and issued spec IDs cannot move projects")
    void spec02_issuedIdPrefixAndMoveGuards(Scenario s) {
        SaveService save = s.bean(SaveService.class);
        String other = s.otherProject();
        s.grant(Scenario.AUTHOR, other, "spec");

        Expect.fails(() -> save.save(Scenario.AUTHOR, s.create("spec", "OTHER-S-0001", s.specFields("bad"))),
                ValidationCode.ID_PREFIX_MISMATCH);
        Expect.fails(() -> save.save(Scenario.AUTHOR, s.create("spec", "OTHER-S-0000", s.specFields("zero"))),
                ValidationCode.ID_PREFIX_MISMATCH);

        SaveResult issued = s.newSpec("issued");
        Expect.fails(() -> save.save(Scenario.AUTHOR, s.edit("spec", issued.id(), 1, Map.of("project_id", other))),
                TransitionCode.PROJECT_MOVE_FORBIDDEN);

        SaveResult freeId = save.save(Scenario.AUTHOR, s.create("spec", s.code() + ":CUSTOM-SPEC",
                s.specFields("movable")));
        assertThat(save.save(Scenario.AUTHOR, s.edit("spec", freeId.id(), 1, Map.of("project_id", other))).version())
                .isEqualTo(2);
    }
}
