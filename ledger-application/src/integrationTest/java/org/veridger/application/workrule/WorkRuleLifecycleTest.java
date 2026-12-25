// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.veridger.apptest.Refusals.refusal;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.support.LinkedSetOrder;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.WorkRuleContext;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.application.workrule.WorkRuleModels.PublishPreview;
import org.veridger.application.workrule.WorkRuleModels.PublishResult;
import org.veridger.application.workrule.WorkRuleModels.RevertResult;
import org.veridger.application.workrule.WorkRuleModels.RulesSnapshot;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.AdrService;
import org.veridger.application.write.WriteResult.AdrResult;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.workrule.RulesEnforce;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleMarkdown;
import org.veridger.domain.workrule.WorkRuleSetState;
import org.veridger.testing.TestOwners;

/**
 * End-to-end PostgreSQL tests for work-rule set lifecycle, namespace uniqueness, drafts, immutable revisions,
 * overrides, limits, ADR references, revert, and Markdown import.
 */
@VeridgerKind("INT")
@WorkRuleContext
class WorkRuleLifecycleTest {

    private static final String PUBLISH_REASON = "publish work rules for integration test";

    @Autowired
    private WorkRuleReadService read;

    @Autowired
    private WorkRuleSetService sets;

    @Autowired
    private WorkRuleDraftService drafts;

    @Autowired
    private WorkRulePublishService publish;

    @Autowired
    private ProjectService projects;

    private static DraftInput addDraft(String title, String body, String level, List<String> phases,
            @Nullable String adrRef, @Nullable String overrides, @Nullable Integer sortOrder) {
        return new DraftInput(null, WorkRuleDraftAction.ADD, level, phases, "ALL", "PROCESS",
                adrRef, null, overrides, sortOrder, title, body);
    }

    private static DraftInput changeDraft(String ruleId, String title, String body, List<String> phases,
            @Nullable String adrRef, @Nullable String sourceQuote, @Nullable String overrides,
            @Nullable Integer sortOrder) {
        return new DraftInput(ruleId, WorkRuleDraftAction.CHANGE, "MUST", phases, "ALL", "PROCESS",
                adrRef, sourceQuote, overrides, sortOrder, title, body);
    }

    private static DraftInput retireDraft(String ruleId) {
        return new DraftInput(ruleId, WorkRuleDraftAction.RETIRE, "MUST", List.of("GENERAL"), "ALL", "PROCESS",
                null, null, null, null, null, null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8883")
    @Test
    @DisplayName("Namespace uniqueness, draft isolation before publish, NO_CHANGE vs source_quote change, and revive ver_no")
    void lifecycleDraftsPublishNoChangeSourceQuoteAndRevive(Scenario s) {
        // New project starts at rev 0, sha256 null, 0 rules, NONE enforce
        RulesSnapshot initial = read.readRules(s.projectId(), null, null, true, null, "json", null, null);
        assertThat(initial.rulesRev()).isZero();
        assertThat(initial.rulesSha256()).isNull();
        assertThat(initial.rulesEnforce()).isEqualTo(RulesEnforce.NONE);
        assertThat(initial.rules()).isEmpty();

        // Unified code namespace: shared set with existing project code -> DUPLICATE_KEY
        assertThatThrownBy(() -> sets.addSharedSet(s.code(), "Dup", TestOwners.OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY));

        // Dash in set code -> VALIDATION_FAILED
        assertThatThrownBy(() -> sets.addSharedSet("BAD-CODE", "Bad", TestOwners.OWNER))
                .satisfies(refusal("set_code", ValidationReason.MUST_MATCH, ProjectCode.FORMAT.pattern()));

        // Project with existing shared set code -> DUPLICATE_KEY
        String sharedCode = "SHR" + s.code();
        sets.addSharedSet(sharedCode, "Shared Rules", TestOwners.OWNER);
        assertThatThrownBy(() -> projects.add(new ProjectCommand("p-dup-" + s.code(), sharedCode, "Dup"),
                TestOwners.OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY));

        // Save ADD draft: not visible in ledger_rules before publish
        DraftItemView d1 = s.stageDraft(s.code(),
                addDraft("Test first", "Run full tests before completing.", "MUST",
                        List.of("BEFORE_COMPLETE", "GENERAL"), null, null, 1));
        assertThat(d1.ruleId()).isEqualTo(s.code() + "-R-0001");
        RulesSnapshot beforePub = read.readRules(s.projectId(), null, null, true, null, "json", null, null);
        assertThat(beforePub.rulesRev()).isZero();
        assertThat(beforePub.rules()).isEmpty();

        // Stale expectedDraftRev -> VERSION_CONFLICT
        PublishPreview preview = publish.previewPublish(s.code());
        assertThat(preview.noChange()).isFalse();
        assertThatThrownBy(() -> publish.publishAsOwner(s.code(), PUBLISH_REASON, preview.draftRev() + 99,
                TestOwners.OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.VERSION_CONFLICT));

        // Publish rev 1
        PublishResult pub1 = publish.publishAsOwner(s.code(), PUBLISH_REASON, preview.draftRev(), TestOwners.OWNER);
        assertThat(pub1.setRevNo()).isEqualTo(1L);
        assertThat(pub1.affectedProjects()).singleElement().satisfies(a -> {
            assertThat(a.projectId()).isEqualTo(s.projectId());
            assertThat(a.rulesRev()).isEqualTo(1L);
        });

        // Identical CHANGE draft -> NO_CHANGE
        s.stageDraft(s.code(),
                changeDraft(d1.ruleId(), "Test first", "Run full tests before completing.",
                        List.of("BEFORE_COMPLETE", "GENERAL"), null, null, null, 1));
        assertThatThrownBy(() -> publish.publishAsOwner(s.code(), PUBLISH_REASON, null, TestOwners.OWNER))
                .isInstanceOfSatisfying(TransitionException.class,
                        e -> assertThat(e.code()).isEqualTo(TransitionCode.NO_CHANGE));

        // source_quote-only change is NOT NO_CHANGE
        s.stageDraft(s.code(),
                changeDraft(d1.ruleId(), "Test first", "Run full tests before completing.",
                        List.of("BEFORE_COMPLETE", "GENERAL"), null, "User quote 1", null, 1));
        PublishResult pub2 = publish.publishAsOwner(s.code(), PUBLISH_REASON, null, TestOwners.OWNER);
        assertThat(pub2.setRevNo()).isEqualTo(2L);
        assertThat(pub2.setSha256()).isNotEqualTo(pub1.setSha256());

        // Retire all rules -> rev 3 with 0 active rules
        s.stageDraft(s.code(), retireDraft(d1.ruleId()));
        PublishResult pub3 = publish.publishAsOwner(s.code(), PUBLISH_REASON, null, TestOwners.OWNER);
        assertThat(pub3.setRevNo()).isEqualTo(3L);
        RulesSnapshot afterRetire = read.readRules(s.projectId(), null, null, true, null, "json", null, null);
        assertThat(afterRetire.rulesRev()).isEqualTo(3L);
        assertThat(afterRetire.rules()).isEmpty();

        // Revive retired rule with identical content -> new ver_no = 3 (not reusing ver 2!)
        s.stageDraft(s.code(),
                changeDraft(d1.ruleId(), "Test first", "Run full tests before completing.",
                        List.of("BEFORE_COMPLETE", "GENERAL"), null, "User quote 1", null, 1));
        PublishResult pub4 = publish.publishAsOwner(s.code(), PUBLISH_REASON, null, TestOwners.OWNER);
        assertThat(pub4.setRevNo()).isEqualTo(4L);
        RulesSnapshot afterRevive = read.readRules(s.projectId(), null, null, true, null, "json", null, null);
        assertThat(afterRevive.rules()).singleElement().satisfies(r -> {
            assertThat(r.ruleId()).isEqualTo(d1.ruleId());
            assertThat(r.verNo()).isEqualTo(3L);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8884")
    @Test
    @DisplayName("Rev monotonicity on unlink/relink, exact empty composition hash, set link constraints, and reorder")
    void revMonotonicityAndSharedSetLinking(Scenario s) {
        // Create dedicated project BETA so we can assert the exact empty-composition hash vector
        String betaId = "BETA";
        String betaCode = "BETA";
        projects.add(new ProjectCommand(betaId, betaCode, "Beta Project"), TestOwners.OWNER);

        String demo = "DEMO" + s.code();
        String extra = "EXT" + s.code();
        sets.addSharedSet(demo, "Demo Shared", TestOwners.OWNER);
        sets.addSharedSet(extra, "Extra Shared", TestOwners.OWNER);

        // Linking unpublished set does NOT advance head
        assertThat(sets.linkSharedSet(betaId, demo, null, TestOwners.OWNER)).isEmpty();
        assertThat(read.readRules(betaId, null, null, false, null, "json", null, null).rulesRev()).isZero();

        // First publish (even with 0 drafts -> empty set rev 1) advances linked project head to rev 1
        s.stageDraft(demo, addDraft("Shared rule", "Shared body", "MUST", List.of("GENERAL"),
                null, null, 10));
        PublishResult demoPub = publish.publishAsOwner(demo, PUBLISH_REASON, null, TestOwners.OWNER);
        assertThat(demoPub.setRevNo()).isEqualTo(1L);
        assertThat(read.readRules(betaId, null, null, false, null, "json", null, null).rulesRev()).isEqualTo(1L);

        // Unlinking DEMO from BETA advances head to rev 2 with empty composition hash 'VWP14:BETA[0]'
        var unlinked = sets.unlinkSharedSet(betaId, demo, TestOwners.OWNER);
        assertThat(unlinked).isPresent();
        RulesSnapshot emptyRev2 = read.readRules(betaId, null, null, false, null, "json", null, null);
        assertThat(emptyRev2.rulesRev()).isEqualTo(2L);
        assertThat(emptyRev2.composition()).isEmpty();
        assertThat(emptyRev2.rulesSha256())
                .isEqualTo("c933af978c8cfc74e18e7188a76c4b5113c42542f21bed3115f004417b09247e");

        // Relinking DEMO advances head to rev 3 with no PK collision
        var relinked = sets.linkSharedSet(betaId, demo, 10, TestOwners.OWNER);
        assertThat(relinked).isPresent();
        assertThat(read.readRules(betaId, null, null, false, null, "json", null, null).rulesRev()).isEqualTo(3L);

        // Publish extra set, link it, then reorder -> advances head +1 and flips composition order
        s.stageDraft(extra, addDraft("Extra rule", "Extra body", "SHOULD", List.of("GENERAL"),
                null, null, 10));
        publish.publishAsOwner(extra, PUBLISH_REASON, null, TestOwners.OWNER);
        sets.linkSharedSet(betaId, extra, 20, TestOwners.OWNER);
        assertThat(read.readRules(betaId, null, null, false, null, "json", null, null).composition())
                .extracting(WorkRuleModels.CompositionEntry::setCode).containsExactly(demo, extra);
        var reordered = sets.reorderLinkedSets(betaId, List.of(extra, demo), LinkedSetOrder.shown(read, betaId), TestOwners.OWNER);
        assertThat(reordered).isPresent();
        assertThat(read.readRules(betaId, null, null, false, null, "json", null, null).composition())
                .extracting(WorkRuleModels.CompositionEntry::setCode).containsExactly(extra, demo);

        // Retiring a linked set -> VALIDATION_FAILED; linking PROJECT set -> VALIDATION_FAILED
        assertThatThrownBy(() -> sets.retireSharedSet(demo, TestOwners.OWNER))
                .satisfies(refusal("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, demo));
        assertThatThrownBy(() -> sets.linkSharedSet(betaId, s.code(), null, TestOwners.OWNER))
                .satisfies(refusal("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, s.code()));

        // Switching linked set to all_projects=true removes explicit link so it enters composition once
        sets.setAllProjects(demo, true, "apply globally for test", TestOwners.OWNER);
        assertThat(read.readRules(betaId, null, null, false, null, "json", null, null).composition())
                .extracting(WorkRuleModels.CompositionEntry::setCode).containsExactly(demo, extra);

        // Linking a global set -> VALIDATION_FAILED; retiring a global set -> VALIDATION_FAILED
        assertThatThrownBy(() -> sets.linkSharedSet(s.projectId(), demo, null, TestOwners.OWNER))
                .satisfies(refusal("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, demo));
        assertThatThrownBy(() -> sets.retireSharedSet(demo, TestOwners.OWNER))
                .satisfies(refusal("set_code", ValidationReason.WORK_RULE_SET_CONSTRAINT, demo));

        // New project created while published global set exists starts at rev 1
        String gammaId = "gamma-" + s.code().toLowerCase();
        String gammaCode = "GAM" + s.code();
        projects.add(new ProjectCommand(gammaId, gammaCode, "Gamma"), TestOwners.OWNER);
        RulesSnapshot gamma = read.readRules(gammaId, null, null, false, null, "json", null, null);
        assertThat(gamma.rulesRev()).isEqualTo(1L);
        assertThat(gamma.composition()).extracting(WorkRuleModels.CompositionEntry::setCode).containsExactly(demo);

        // Turn off all_projects so it does not pollute other tests in the shared schema, then retire
        sets.setAllProjects(demo, false, "disable global after test", TestOwners.OWNER);
        assertThat(sets.retireSharedSet(demo, TestOwners.OWNER).state()).isEqualTo(WorkRuleSetState.RETIRED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8885")
    @Test
    @DisplayName("Overrides validation (missing, same-set, cycle), ADR reference validation, revert, and markdown import")
    void overridesAdrRevertAndMarkdownImport(Scenario s) {
        AdrService adrs = s.bean(AdrService.class);

        // Create an ADR in s's project and another project's ADR
        AdrResult localAdr = adrs.save(Scenario.AUTHOR, new AdrSaveCommand(Scenario.uuid(), null, null,
                s.projectId(), "Local ADR", "ctx", "dec", null, null, null, null, "ACCEPTED",
                List.of(), null, null, Scenario.REASON));
        String otherProj = "other-" + s.code().toLowerCase();
        String otherCode = "OTH" + s.code();
        projects.add(new ProjectCommand(otherProj, otherCode, "Other"), TestOwners.OWNER);
        s.ctx().bean(org.veridger.application.admin.GrantService.class).grant(
                new org.veridger.application.admin.GrantService.GrantCommand(Scenario.AUTHOR, otherProj,
                        List.of("adr_create", "adr_update"), null, null),
                TestOwners.OWNER);
        AdrResult foreignAdr = adrs.save(Scenario.AUTHOR, new AdrSaveCommand(Scenario.uuid(), null, null,
                otherProj, "Foreign ADR", "ctx", "dec", null, null, null, null, "ACCEPTED",
                List.of(), null, null, Scenario.REASON));

        // PROJECT set accepts local ADR, rejects foreign ADR and missing ADR
        assertThatThrownBy(() -> drafts.saveDraftAsOwner(s.code(),
                addDraft("Bad ADR", "Body", "MUST", List.of("GENERAL"), foreignAdr.id(), null, 1), read.findSet(s.code()).draftRev(),
                TestOwners.OWNER))
                .satisfies(refusal("adr_ref", ValidationReason.WORK_RULE_ADR_INVALID, foreignAdr.id()));
        assertThatThrownBy(() -> drafts.saveDraftAsOwner(s.code(),
                addDraft("Missing ADR", "Body", "MUST", List.of("GENERAL"), s.code() + "-ADR-9999", null, 1), read.findSet(s.code()).draftRev(),
                TestOwners.OWNER))
                .satisfies(refusal("adr_ref", ValidationReason.WORK_RULE_ADR_INVALID, s.code() + "-ADR-9999"));

        DraftItemView projR1 = s.stageDraft(s.code(),
                addDraft("Rule 1", "Body 1", "MUST", List.of("GENERAL"), localAdr.id(), null, 10));
        PublishResult rev1 = publish.publishAsOwner(s.code(), PUBLISH_REASON, null, TestOwners.OWNER);

        // SHARED set accepts any project's ADR
        String sh = "SHOV" + s.code();
        sets.addSharedSet(sh, "Override Shared", TestOwners.OWNER);
        DraftItemView shR1 = s.stageDraft(sh,
                addDraft("Shared 1", "Body", "MUST", List.of("GENERAL"), foreignAdr.id(), null, 10));
        publish.publishAsOwner(sh, PUBLISH_REASON, null, TestOwners.OWNER);

        // Missing override target -> VALIDATION_FAILED at publish
        DraftItemView badMissing = s.stageDraft(s.code(),
                addDraft("Bad ov", "Body", "MUST", List.of("GENERAL"), null, sh + "-R-9999", 20));
        assertThatThrownBy(() -> publish.publishAsOwner(s.code(), PUBLISH_REASON, null, TestOwners.OWNER))
                .satisfies(refusal("overrides_rule_id", ValidationReason.WORK_RULE_OVERRIDE_INVALID, sh + "-R-9999"));
        s.discardDraft(s.code(), badMissing.ruleId());

        // Same-set override -> VALIDATION_FAILED
        DraftItemView badSame = s.stageDraft(s.code(),
                addDraft("Bad same", "Body", "MUST", List.of("GENERAL"), null, projR1.ruleId(), 20));
        assertThatThrownBy(() -> publish.publishAsOwner(s.code(), PUBLISH_REASON, null, TestOwners.OWNER))
                .satisfies(refusal("overrides_rule_id", ValidationReason.WORK_RULE_OVERRIDE_INVALID, projR1.ruleId()));
        s.discardDraft(s.code(), badSame.ruleId());

        // Cross-set valid override: projR1 overrides shR1; then shR1 trying to override projR1 -> cycle!
        s.stageDraft(s.code(),
                changeDraft(projR1.ruleId(), "Rule 1", "Body 1", List.of("GENERAL"),
                        localAdr.id(), null, shR1.ruleId(), 10));
        publish.publishAsOwner(s.code(), PUBLISH_REASON, null, TestOwners.OWNER);

        s.stageDraft(sh,
                changeDraft(shR1.ruleId(), "Shared 1", "Body", List.of("GENERAL"),
                        foreignAdr.id(), null, projR1.ruleId(), 10));
        assertThatThrownBy(() -> publish.publishAsOwner(sh, PUBLISH_REASON, null, TestOwners.OWNER))
                .satisfies(refusal("overrides_rule_id", ValidationReason.WORK_RULE_OVERRIDE_INVALID, shR1.ruleId()));
        s.discardDraft(sh, shR1.ruleId());

        // Add rule 2 and publish rev 3, plus stage an uncommitted ADD draft; then revert drafts to rev 1
        s.stageDraft(s.code(),
                addDraft("Rule 2", "Body 2", "SHOULD", List.of("GENERAL"), null, null, 20));
        publish.publishAsOwner(s.code(), PUBLISH_REASON, null, TestOwners.OWNER);
        s.stageDraft(s.code(),
                addDraft("Unpublished pending", "Pending", "SHOULD", List.of("GENERAL"), null, null, 30));

        RevertResult reverted = drafts.revertDraftsToRevAsOwner(s.code(), 1L,
                s.shownDraftRev(s.code()), TestOwners.OWNER);
        assertThat(reverted.deletedDrafts()).isEqualTo(1);
        PublishResult afterRevert = publish.publishAsOwner(s.code(), "revert to rev 1", null, TestOwners.OWNER);
        RulesSnapshot snap = read.readRules(s.projectId(), null, null, true, null, "json", null, null);
        assertThat(snap.rules()).singleElement().satisfies(r -> {
            assertThat(r.ruleId()).isEqualTo(projR1.ruleId());
            assertThat(r.overridesRuleId()).isNull();
        });
        // Add-only rev 5 -> revert back to rev 4 reproduces identical set hash because ver_no matches
        s.stageDraft(s.code(),
                addDraft("Rule 3", "Body 3", "SHOULD", List.of("GENERAL"), null, null, 30));
        publish.publishAsOwner(s.code(), "add rule 3", null, TestOwners.OWNER);
        drafts.revertDraftsToRevAsOwner(s.code(), afterRevert.setRevNo(),
                s.shownDraftRev(s.code()), TestOwners.OWNER);
        PublishResult backToRev4 = publish.publishAsOwner(s.code(), "revert add-only rev", null, TestOwners.OWNER);
        assertThat(backToRev4.setSha256()).isEqualTo(afterRevert.setSha256());

        // Markdown import (dry-run does not create drafts; real import creates ADD drafts without publishing)
        String md = "## SECURITY\n- MUST never print secrets in logs\n## DOCS\n- 권장: keep bilingual guides synced\n";
        List<DraftItemView> dry = drafts.importMarkdownAsOwner(s.code(), md, true, TestOwners.OWNER);
        assertThat(dry).hasSize(2);
        assertThat(read.draftsOfSet(s.code())).isEmpty();
        List<DraftItemView> imported = drafts.importMarkdownAsOwner(s.code(), md, false, TestOwners.OWNER);
        assertThat(imported).hasSize(2);
        assertThat(imported.get(0).level().name()).isEqualTo("MUST");
        assertThat(imported.get(0).kindCode()).isEqualTo("SECURITY");
        assertThat(imported.get(1).level().name()).isEqualTo("SHOULD");
        assertThat(imported.get(1).kindCode()).isEqualTo("DOCS");

        // Markdown render matches WorkRuleMarkdown header & format rules
        String rendered = read.renderMarkdown(s.projectId(), "en");
        assertThat(WorkRuleMarkdown.hasHeader(rendered.getBytes(java.nio.charset.StandardCharsets.UTF_8))).isTrue();
        assertThatThrownBy(() -> read.readRules(s.projectId(), "GENERAL", null, null, null, "markdown", "en", null))
                .satisfies(refusal("format", ValidationReason.WORK_RULES_MARKDOWN_CONFLICT));
        assertThat(rev1.setRevNo()).isEqualTo(1L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10214")
    @Test
    @DisplayName("an exported rule keeps its ADR when it is imported into the set of its project; a set whose project has no such ADR takes no rule of the document, and its drafts and their revision stay")
    void anImportedExportIsTakenAsAWhole(Scenario s) {
        AdrResult adr = s.bean(AdrService.class).save(Scenario.AUTHOR, new AdrSaveCommand(Scenario.uuid(), null, null,
                s.projectId(), "Decision", "ctx", "dec", null, null, null, null, "ACCEPTED", List.of(), null, null, Scenario.REASON));
        s.stageDraft(s.code(), addDraft("Without a decision", "Body", "MUST", List.of("GENERAL"), null, null, 10));
        s.stageDraft(s.code(), addDraft("With a decision", "Body", "SHOULD", List.of("GENERAL"), adr.id(), null, 20));
        publish.publishAsOwner(s.code(), PUBLISH_REASON, null, TestOwners.OWNER);
        String document = read.renderMarkdown(s.projectId(), "en");
        String otherCode = "IMP" + s.code();
        projects.add(new ProjectCommand("imp-" + s.projectId(), otherCode, "Other"), TestOwners.OWNER);
        long before = s.shownDraftRev(otherCode);

        assertThatThrownBy(() -> drafts.importMarkdown(otherCode, document, before, TestOwners.OWNER))
                .satisfies(refusal("adr_ref", ValidationReason.WORK_RULE_ADR_INVALID, adr.id()));

        assertThat(read.draftsOfSet(otherCode)).isEmpty();
        assertThat(s.shownDraftRev(otherCode)).isEqualTo(before);
        assertThat(drafts.importMarkdown(s.code(), document, s.shownDraftRev(s.code()), TestOwners.OWNER).items())
                .extracting(DraftItemView::title, DraftItemView::adrRef, DraftItemView::sortOrder)
                .containsExactly(tuple("Without a decision", null, 30), tuple("With a decision", adr.id(), 40));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10215")
    @Test
    @DisplayName("an import takes a document of 256 KiB of UTF-8 and refuses one byte more, however few characters it has")
    void anImportHasALimitInBytes(Scenario s) {
        String largest = "가".repeat(WorkRuleDraftService.MAX_IMPORT_BYTES / 3) + "a";
        assertThat(largest.getBytes(StandardCharsets.UTF_8)).hasSize(WorkRuleDraftService.MAX_IMPORT_BYTES);

        assertThat(drafts.previewImport(s.code(), largest).items()).isEmpty();
        assertThatThrownBy(() -> drafts.previewImport(s.code(), largest + "a")).satisfies(refusal("content",
                ValidationReason.WORK_RULES_IMPORT_TOO_LARGE, Integer.toString(WorkRuleDraftService.MAX_IMPORT_BYTES)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8886")
    @Test
    @DisplayName("RULES_LIMIT enforces 200 active rules per set and 65536 canonical bytes")
    void rulesLimitsEnforced(Scenario s) {
        String bigByteSet = "BIGB" + s.code();
        sets.addSharedSet(bigByteSet, "Big Bytes", TestOwners.OWNER);
        sets.linkSharedSet(s.projectId(), bigByteSet, null, TestOwners.OWNER);
        String body3800 = "x".repeat(3800);
        // 18 rules * ~3850 bytes > 65536 bytes
        for (int i = 0; i < 18; i++) {
            s.stageDraft(bigByteSet,
                    addDraft("Big rule " + i, body3800, "SHOULD", List.of("GENERAL"), null, null, i));
        }
        assertThatThrownBy(() -> publish.publishAsOwner(bigByteSet, PUBLISH_REASON, null, TestOwners.OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.RULES_LIMIT));

        String manySet = "MANY" + s.code();
        sets.addSharedSet(manySet, "Too Many Rules", TestOwners.OWNER);
        for (int i = 0; i < 201; i++) {
            s.stageDraft(manySet,
                    addDraft("R" + i, "B" + i, "SHOULD", List.of("GENERAL"), null, null, i));
        }
        assertThatThrownBy(() -> publish.publishAsOwner(manySet, PUBLISH_REASON, null, TestOwners.OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.RULES_LIMIT));
    }
}
