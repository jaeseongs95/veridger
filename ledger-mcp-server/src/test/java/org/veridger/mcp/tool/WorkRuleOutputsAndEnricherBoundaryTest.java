// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.workrule.WorkRuleModels;
import org.veridger.application.workrule.WorkRuleNoticeService;
import org.veridger.application.write.WriteStatus;
import org.veridger.domain.workrule.RulesEnforce;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.domain.workrule.WorkRuleRole;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Boundary tests for {@link WorkRuleOutputs} DTO mapping, the lists that its JSON leaves out, and
 * {@link WorkRuleNoticeEnricher} fallback/argument-extraction paths.
 */
@VeridgerKind("UNIT")
class WorkRuleOutputsAndEnricherBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-13T00:00:00Z");
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private record CustomNoticeable(@Nullable List<WorkRuleOutputs.RuleNotice> notices)
            implements WorkRuleOutputs.Noticeable<CustomNoticeable> {

        @Override
        public CustomNoticeable withRulesNotice(List<WorkRuleOutputs.RuleNotice> next) {
            return new CustomNoticeable(next);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6768")
    @Test
    @DisplayName("WorkRuleOutputs reads a list that the JSON leaves out as empty, maps RuleChangePair, nullable draft/proposal enums, and "
            + "empty notices/checks")
    void workRuleOutputsNullNormalizationAndMappings() {
        // The JSON of an answer leaves an empty list out: read back, the list is empty and not missing
        assertThat(MAPPER.readValue("{\"ver_no\":1,\"sort_order\":1}", WorkRuleOutputs.RuleItem.class).phases())
                .isEmpty();
        WorkRuleOutputs.RuleChanges emptyChanges = MAPPER.readValue("{}", WorkRuleOutputs.RuleChanges.class);
        assertThat(emptyChanges.added()).isEmpty();
        assertThat(emptyChanges.changed()).isEmpty();
        assertThat(emptyChanges.retired()).isEmpty();

        WorkRuleOutputs.Rules emptyRules = MAPPER.readValue("{\"rules_rev\":0}", WorkRuleOutputs.Rules.class);
        assertThat(emptyRules.composition()).isEmpty();
        assertThat(emptyRules.rules()).isNull();

        assertThat(MAPPER.readValue("{\"sort_order\":0,\"version\":0}", WorkRuleOutputs.DraftItem.class).phases())
                .isEmpty();
        WorkRuleOutputs.DraftDiff emptyDraftDiff = MAPPER.readValue("{}", WorkRuleOutputs.DraftDiff.class);
        assertThat(emptyDraftDiff.added()).isEmpty();
        assertThat(emptyDraftDiff.changed()).isEmpty();
        assertThat(emptyDraftDiff.retired()).isEmpty();

        assertThat(MAPPER.readValue("{\"stale\":false,\"owner_only_override\":false,\"version\":0}",
                WorkRuleOutputs.Proposal.class).phases()).isEmpty();

        WorkRuleOutputs.RuleDrafts emptyDrafts = MAPPER.readValue("{\"draft_rev\":0,\"active_rule_count\":0,"
                + "\"project_canonical_bytes\":0,"
                + "\"untrusted_content\":true}", WorkRuleOutputs.RuleDrafts.class);
        assertThat(emptyDrafts.items()).isEmpty();
        assertThat(emptyDrafts.pendingProposals()).isEmpty();

        WorkRuleOutputs.RulesPublished emptyPublished = MAPPER.readValue("{\"set_rev_no\":1,\"rules_rev\":1}",
                WorkRuleOutputs.RulesPublished.class);
        assertThat(emptyPublished.newVersions()).isEmpty();

        // Empty / null notices and ruleChecks
        assertThat(WorkRuleOutputs.notices(null)).isEmpty();
        assertThat(WorkRuleOutputs.notices(List.of())).isEmpty();
        assertThat(WorkRuleOutputs.ruleChecks(null)).isEmpty();
        assertThat(WorkRuleOutputs.ruleChecks(List.of())).isEmpty();

        // Mapping RuleChangePair in WorkRuleOutputs.rules(...)
        WorkRuleOutputs.Rules mappedRules = WorkRuleOutputs.rules(snapshotWithAChangedRule());
        assertThat(Objects.requireNonNull(mappedRules.changes()).changed()).singleElement().satisfies(pair -> {
            assertThat(pair.id()).isEqualTo("S-R-0001");
            assertThat(pair.fromVerNo()).isEqualTo(1L);
            assertThat(pair.toVerNo()).isEqualTo(2L);
            assertThat(pair.rule().verNo()).isEqualTo(2L);
        });

        // a draft that retires a rule keeps what the rule said; a proposal to retire one carries only the rule
        WorkRuleOutputs.RuleDrafts mappedDrafts = WorkRuleOutputs.drafts(draftsWithARetirement());
        assertThat(mappedDrafts.items()).hasSize(2);
        assertThat(mappedDrafts.items().get(0).level()).isEqualTo("MUST");
        assertThat(mappedDrafts.items().get(0).role()).isEqualTo("ALL");
        assertThat(mappedDrafts.items().get(1).action()).isEqualTo("RETIRE");
        assertThat(mappedDrafts.items().get(1).level()).isEqualTo("SHOULD");
        assertThat(mappedDrafts.items().get(1).role()).isEqualTo("REVIEWER");
        assertThat(mappedDrafts.items().get(1).title()).isEqualTo("Old");
        assertThat(mappedDrafts.pendingProposals()).singleElement().satisfies(p -> {
            assertThat(p.level()).isNull();
            assertThat(p.role()).isNull();
        });
    }

    /** The rules of a project whose one rule changed from version 1 to version 2. */
    private static WorkRuleModels.RulesSnapshot snapshotWithAChangedRule() {
        WorkRuleModels.RuleItemView itemV2 = new WorkRuleModels.RuleItemView("S-R-0001", "S", 2L, WorkRuleLevel.MUST,
                List.of(WorkRulePhase.GENERAL), WorkRuleRole.ALL, "PROCESS", 10, "T", "B", null, null, null,
                "user:owner", NOW);
        return new WorkRuleModels.RulesSnapshot("p1", 2L, "sha", RulesEnforce.ACK,
                List.of(), List.of(itemV2),
                new WorkRuleModels.RuleChanges(List.of(),
                        List.of(new WorkRuleModels.RuleChangePair("S-R-0001", 1L, 2L, itemV2)), List.of()),
                null);
    }

    /** The drafts of a set with one added rule and one retired rule, and a pending proposal to retire that rule. */
    private static WorkRuleModels.RuleDraftsView draftsWithARetirement() {
        WorkRuleModels.DraftItemView fullDraft = new WorkRuleModels.DraftItemView("S-R-0002", "S",
                WorkRuleDraftAction.ADD, WorkRuleLevel.MUST, List.of(WorkRulePhase.GENERAL), WorkRuleRole.ALL,
                "PROCESS", null, null, null, 20, "T", "B", null, null, 0L);
        WorkRuleModels.DraftItemView retiringDraft = new WorkRuleModels.DraftItemView("S-R-0001", "S",
                WorkRuleDraftAction.RETIRE, WorkRuleLevel.SHOULD, List.of(WorkRulePhase.GENERAL), WorkRuleRole.REVIEWER,
                "PROCESS", null, null, null, 10, "Old", "Old body", null, null, 0L);
        WorkRuleModels.ProposalView retireProp = new WorkRuleModels.ProposalView("S-P-0001", "p1", "S",
                WorkRuleDraftAction.RETIRE, "S-R-0001", 1L, 1L, false, false, null, List.of(), null, null, null, null,
                null, null, null, "retire obsolete rule", WorkRuleProposalState.PENDING, "claude:a", NOW, null, null,
                null, 0L);
        return new WorkRuleModels.RuleDraftsView("p1", "S", 1L,
                List.of(fullDraft, retiringDraft), new WorkRuleModels.DraftDiff(List.of(), List.of(), List.of("S-R-0001")), 1,
                0, List.of(retireProp), List.of(retireProp), true);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6769")
    @Test
    @DisplayName("WorkRuleNoticeEnricher handles unknown Noticeable, null arguments, non-Map batch ops, and blank/zero hint filters")
    void noticeEnricherFallbackAndArgumentBoundaries() {
        WorkRuleNoticeService noticeService = mock(WorkRuleNoticeService.class);
        WorkRuleNoticeEnricher enricher = new WorkRuleNoticeEnricher(noticeService);

        // Non-noticeable object passes through unchanged
        Object plain = "plain";
        assertThat(enricher.enrich(plain, Map.of())).isSameAs(plain);

        // Custom Noticeable with null arguments exercises default switch branches and arguments == null guard
        CustomNoticeable custom = new CustomNoticeable(null);
        when(noticeService.forHints(any(), anyCollection(), anyCollection(), anyCollection())).thenReturn(List.of());
        assertThat(enricher.enrich(custom, null)).isSameAs(custom);
        verify(noticeService).forHints(eq(null), eq(java.util.Set.of()), eq(List.of()), eq(java.util.Set.of()));

        // RuleProposed with non-positive historyId, blank projectId, and mixed ops list (non-Map item, blank strings, nested fields)
        WorkRuleNoticeService noticeService2 = mock(WorkRuleNoticeService.class);
        WorkRuleNoticeEnricher enricher2 = new WorkRuleNoticeEnricher(noticeService2);
        when(noticeService2.forHints(any(), anyCollection(), anyCollection(), anyCollection()))
                .thenReturn(List.of(new WorkRuleModels.RuleNotice("p-arg", 2L, null)));

        WorkRuleOutputs.RuleProposed proposed = new WorkRuleOutputs.RuleProposed(WriteStatus.COMMITTED, "S-P-0001",
                "   ", "S", "ADD", 0L, "claude:s1", null, null);
        Map<String, Object> args = Map.of(
                "project_id", "   ",
                "a", "E-I-0001",
                "b", 12345,
                "ops", List.of(
                        "not-a-map",
                        Map.of("project_id", "p-arg", "a", "   ", "fields", Map.of("project_id", "p-nested"))));
        Object enriched = enricher2.enrich(proposed, args);
        assertThat(enriched).isInstanceOfSatisfying(WorkRuleOutputs.RuleProposed.class,
                r -> assertThat(r.rulesNotice()).singleElement()
                        .extracting(WorkRuleOutputs.RuleNotice::projectId).isEqualTo("p-arg"));

        verify(noticeService2).forHints(eq("claude:s1"), eq(Set.of("p-arg", "p-nested")), eq(List.of()),
                eq(Set.of("E-I-0001")));

        // The answer of every kind of write carries the notice, which is looked up for the author of the write
        WorkRuleNoticeService noticeService3 = mock(WorkRuleNoticeService.class);
        WorkRuleNoticeEnricher enricher3 = new WorkRuleNoticeEnricher(noticeService3);
        when(noticeService3.forHints(any(), anyCollection(), anyCollection(), anyCollection()))
                .thenReturn(List.of(new WorkRuleModels.RuleNotice("p1", 1L, null)));
        assertThat(allNoticeables().stream().<Class<?>>map(Object::getClass)).as("every answer that can carry a notice")
                .containsExactlyInAnyOrderElementsOf(noticeableTypes());
        for (Object dto : allNoticeables()) {
            Object noticed = enricher3.enrich(dto, Map.of("ops", List.of(Map.of("fields", "not-a-map"))));
            JsonNode notice = MAPPER.valueToTree(noticed).path("rules_notice");
            assertThat(notice.size()).as("the notices of %s", dto).isOne();
            assertThat(notice.get(0).path("project_id").asString()).as("the notice of %s", dto).isEqualTo("p1");
        }
        verify(noticeService3, times(allNoticeables().size())).forHints(eq("claude:s2"), anyCollection(), anyCollection(),
                anyCollection());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7865")
    @Test
    @DisplayName("a committed write whose notice cannot be looked up is answered as it was stored, without the notice")
    void aFailedLookupOfTheNoticeLeavesTheAnswerOfTheWrite() {
        WorkRuleNoticeService unreachable = mock(WorkRuleNoticeService.class);
        when(unreachable.forHints(any(), anyCollection(), anyCollection(), anyCollection()))
                .thenThrow(new DataAccessResourceFailureException("the database does not answer"));
        WriteOutputs.Saved saved = new WriteOutputs.Saved(WriteStatus.COMMITTED, "task", "E-T-0001", 1L, 10L, "claude:s1", null,
                null);

        assertThat(new WorkRuleNoticeEnricher(unreachable).enrich(saved, Map.of())).isEqualTo(saved);
    }

    /** The records of the answers of the writes that say they carry a notice. */
    private static List<Class<?>> noticeableTypes() {
        return Stream.of(WriteOutputs.class, AdrOutputs.class, WorkRuleOutputs.class)
                .flatMap(outputs -> Stream.of(outputs.getDeclaredClasses()))
                .filter(type -> type.isRecord() && WorkRuleOutputs.Noticeable.class.isAssignableFrom(type)).toList();
    }

    /** One answer of every write that carries a notice. */
    private static List<Object> allNoticeables() {
        String author = "claude:s2";
        return List.of(
                new WorkRuleOutputs.RuleProposed(WriteStatus.COMMITTED, "E-P-0001", "p1", "E", "ADD", 1L, author, null, null),
                new WriteOutputs.Saved(WriteStatus.COMMITTED, "task", "E-T-0001", 1L, 10L, author, null, null),
                new WriteOutputs.Transitioned(WriteStatus.COMMITTED, "task", "E-T-0001", "PLANNED", "ACTIVE", 2L, 11L,
                        author, null, null),
                new WriteOutputs.DeliverableRecorded(WriteStatus.COMMITTED, "task", "E-T-0001", 1L, "ACTIVE", author,
                        2L, 12L, 13L, author, null, null),
                new WriteOutputs.CaseRecorded(WriteStatus.COMMITTED, "issue", "E-I-0001", 1L, "E-I-0001", 14L, author,
                        null, null),
                new WriteOutputs.Linked(WriteStatus.COMMITTED, "link", "X", false, 15L, author, null, null),
                new WriteOutputs.Corrected(WriteStatus.COMMITTED, 10L, 16L, author, null, null),
                new WriteOutputs.VerificationRecorded(WriteStatus.COMMITTED, "V-1", "p1", "PASS", List.of(), 17L,
                        author, null, null),
                new WriteOutputs.TestCaseSaved(WriteStatus.COMMITTED, "p1", "P1-TC-UNIT-0001", "UNIT", "Case title",
                        "ACTIVE", 0L, List.of("M1"), 18L, author, null, null),
                new WriteOutputs.TestSynced(WriteStatus.COMMITTED, "p1", "backend", List.of("M1"), 1, 1, 0, List.of(), 0,
                        List.of(), 1, 0, 19L, author, null, null, null, null),
                new WriteOutputs.TestResultsRecorded(WriteStatus.COMMITTED, "p1", "M1", "RUN1", "k", false, 1, 0,
                        0, 0, 0, 1, 1, 0, 20L, author, null, "COMPLETE", null, null, null),
                new AdrOutputs.AdrSaved(WriteStatus.COMMITTED, "E-ADR-0001", "p1", "PROPOSED", 1L, List.of(), 20L,
                        author, author, null),
                new WorkRuleOutputs.RuleDecided(WriteStatus.COMMITTED, "E-P-0001", "p1", "E", "ACCEPTED", 1L, 21L,
                        author, null, null),
                new WorkRuleOutputs.RulesPublished(WriteStatus.COMMITTED, "p1", "E", 1L, "sha", 1L, "sha", List.of(),
                        author, null, null),
                new WriteOutputs.Batched(WriteStatus.COMMITTED, 3, author, null, List.of(
                        new WriteOutputs.MilestoneChanged("p1", "M1", "v1", true, 1L, 0L, 0, 0),
                        new WriteOutputs.TestLinkChanged("p1", "task", "E-T-0001", "M1", "ADD", 1, 1, 0, null, null, List.of(), List.of(),
                                22L)), null));
    }
}
