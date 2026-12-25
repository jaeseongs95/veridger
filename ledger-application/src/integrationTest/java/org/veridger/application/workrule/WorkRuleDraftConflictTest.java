// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.Expect;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.HeldTransaction.Met;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.testing.TestOwners;

/**
 * A draft that somebody staged is not lost to a request that did not see it: the owner's save and discard name the drafts that
 * their page showed.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class WorkRuleDraftConflictTest {

    /** What a refused request must leave as it was: the drafts and the rows that tell who changed what. */
    private record Stored(List<DraftItemView> drafts, long draftRev, long setAudits, long history) {

        static Stored of(Scenario s) {
            return new Stored(s.bean(WorkRuleReadService.class).draftsOfSet(s.code()), s.shownDraftRev(s.code()),
                    s.ownerAuditCountForSubject(s.code()), s.historyCount());
        }
    }

    private static DraftInput draft(@Nullable String ruleId, WorkRuleDraftAction action, String title) {
        return new DraftInput(ruleId, action, "MUST", List.of("GENERAL"), "ALL", "PROCESS", null, null, null, 10, title,
                "The body of the rule.");
    }

    /** A rule of the project that is published, so that it can be changed and retired. */
    private static String publishedRule(Scenario s) {
        String ruleId = s.stageDraft(s.code(), draft(null, WorkRuleDraftAction.ADD, "Published")).ruleId();
        s.bean(WorkRulePublishService.class).publishAsOwner(s.code(), Scenario.REASON, null, TestOwners.OWNER);
        return ruleId;
    }

    private static void save(Scenario s, DraftInput input, long shownDraftRev) {
        s.bean(WorkRuleDraftService.class).saveDraftAsOwner(s.code(), input, shownDraftRev, TestOwners.OWNER);
    }

    @ParameterizedTest
    @EnumSource(value = WorkRuleDraftAction.class, names = {"CHANGE", "RETIRE"})
    @DisplayName("A draft of a published rule that was staged after the page was opened is not replaced by an edit or a retirement from that page: VERSION_CONFLICT, the draft stays and nothing is audited; from the page as it is now the save goes through")
    void aSaveDoesNotReplaceADraftThatItsPageDidNotShow(WorkRuleDraftAction action, Scenario s) {
        String ruleId = publishedRule(s);
        long shown = s.shownDraftRev(s.code());
        s.stageDraft(s.code(), draft(ruleId, WorkRuleDraftAction.CHANGE, "Staged since"));
        Stored before = Stored.of(s);
        DraftInput mine = draft(ruleId, action, "From the old page");

        Expect.fails(() -> save(s, mine, shown), ConflictCode.VERSION_CONFLICT);

        assertThat(Stored.of(s)).isEqualTo(before);
        assertThat(before.drafts()).extracting(DraftItemView::title).containsExactly("Staged since");
        save(s, mine, before.draftRev());
        assertThat(Stored.of(s).drafts()).singleElement().satisfies(saved -> {
            assertThat(saved.action()).isEqualTo(action);
            assertThat(saved.title()).isEqualTo(action == WorkRuleDraftAction.RETIRE ? "Published" : "From the old page");
        });
    }

    @Test
    @DisplayName("An edit of the draft of a new rule from a page that shows its earlier text is refused with VERSION_CONFLICT: the later text stays and nothing is audited")
    void aSaveDoesNotReplaceALaterTextOfANewRule(Scenario s) {
        String ruleId = s.stageDraft(s.code(), draft(null, WorkRuleDraftAction.ADD, "First text")).ruleId();
        long shown = s.shownDraftRev(s.code());
        s.stageDraft(s.code(), draft(ruleId, WorkRuleDraftAction.ADD, "Later text"));
        Stored before = Stored.of(s);

        Expect.fails(() -> save(s, draft(ruleId, WorkRuleDraftAction.ADD, "From the old page"), shown),
                ConflictCode.VERSION_CONFLICT);

        assertThat(Stored.of(s)).isEqualTo(before);
        assertThat(before.drafts()).extracting(DraftItemView::title).containsExactly("Later text");
    }

    @Test
    @DisplayName("A draft that was edited after the page was opened is not discarded from that page: VERSION_CONFLICT, the edited draft stays and nothing is audited; from the page as it is now it is discarded")
    void aDiscardDoesNotDeleteADraftEditedSince(Scenario s) {
        WorkRuleDraftService drafts = s.bean(WorkRuleDraftService.class);
        String ruleId = s.stageDraft(s.code(), draft(null, WorkRuleDraftAction.ADD, "First text")).ruleId();
        long shown = s.shownDraftRev(s.code());
        s.stageDraft(s.code(), draft(ruleId, WorkRuleDraftAction.ADD, "Later text"));
        Stored before = Stored.of(s);

        Expect.fails(() -> drafts.deleteDraftAsOwner(s.code(), ruleId, shown, TestOwners.OWNER), ConflictCode.VERSION_CONFLICT);

        assertThat(Stored.of(s)).isEqualTo(before);
        assertThat(before.drafts()).extracting(DraftItemView::title).containsExactly("Later text");
        drafts.deleteDraftAsOwner(s.code(), ruleId, before.draftRev(), TestOwners.OWNER);
        assertThat(Stored.of(s).drafts()).isEmpty();
    }

    @Test
    @DisplayName("Of two saves of one rule from the same page at the same time, the one that comes second waits for the first and is refused with VERSION_CONFLICT, so the text of the first stays")
    void ofTwoSavesFromOnePageTheSecondIsRefused(Scenario s) throws Exception {
        String ruleId = publishedRule(s);
        long shown = s.shownDraftRev(s.code());
        // the holder locks the row and leaves it unwritten: only the first save changes what the second one finds
        HeldTransaction<String> holder = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("SELECT set_code FROM work_rule_set WHERE set_code = :code FOR UPDATE").param("code", s.code())
                .query(String.class).single());

        Met<Optional<ErrorCode>, Optional<ErrorCode>> met = holder.commitBeforeBoth(
                () -> Expect.outcome(() -> save(s, draft(ruleId, WorkRuleDraftAction.CHANGE, "First"), shown)),
                () -> Expect.outcome(() -> save(s, draft(ruleId, WorkRuleDraftAction.CHANGE, "Second"), shown)));

        assertThat(met).isEqualTo(new Met<>(Optional.empty(), Optional.of(ConflictCode.VERSION_CONFLICT)));
        assertThat(Stored.of(s).drafts()).extracting(DraftItemView::title).containsExactly("First");
    }
}
