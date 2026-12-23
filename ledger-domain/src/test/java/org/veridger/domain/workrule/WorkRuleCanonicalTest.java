// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import static org.assertj.core.api.Assertions.assertThat;

import java.text.Normalizer;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.value.Sha256;

/** The canonical bytes and digest of a work rule set. */
@VeridgerKind("UNIT")
class WorkRuleCanonicalTest {

    private static WorkRuleCanonical.RuleEntry demoRule() {
        return new WorkRuleCanonical.RuleEntry(
                "DEMO-R-0001",
                1L,
                WorkRuleLevel.MUST,
                WorkRuleRole.ALL,
                "PROCESS",
                null,
                null,
                null,
                1,
                List.of(WorkRulePhase.BEFORE_COMPLETE, WorkRulePhase.GENERAL),
                "테스트 먼저",
                "완료 전에 전체 테스트를 돌린다.\n결과를 VER에 남긴다.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2108")
    @Test
    @DisplayName("Fixed SHA-256 vectors: DEMO set, DEMO project, ALPHA project, empty BETA project, and distinct id alpha-1")
    void fixedSha256Vectors() {
        Sha256 setSha = WorkRuleCanonical.setHash("DEMO", List.of(demoRule()));
        assertThat(setSha.hex()).isEqualTo("21d8bef39d7bab1ecacad29494f5abbc0789b372f8558d3804f395f32aa4f524");

        WorkRuleCanonical.SetEntry demoSet = new WorkRuleCanonical.SetEntry("DEMO", 1L, setSha.hex());

        Sha256 demoProject = WorkRuleCanonical.projectHash("DEMO", List.of(demoSet));
        assertThat(demoProject.hex()).isEqualTo("8d757552a0ca2dc2e54e1c0c3534ea45117babf1c3b9f8787e0bf7e2868cd9b3");

        Sha256 alphaProject = WorkRuleCanonical.projectHash("ALPHA", List.of(demoSet));
        assertThat(alphaProject.hex()).isEqualTo("e4aec08df47896b85dc447ed1c6dae688f9198ba480050e32ded4ddf6d971522");

        Sha256 emptyBeta = WorkRuleCanonical.projectHash("BETA", List.of());
        assertThat(emptyBeta.hex()).isEqualTo("c933af978c8cfc74e18e7188a76c4b5113c42542f21bed3115f004417b09247e");

        Sha256 alphaOne = WorkRuleCanonical.projectHash("alpha-1", List.of(demoSet));
        assertThat(alphaOne.hex()).isEqualTo("454380143f8addadef7710db9e2da3591ebde2cf418a39ab102f6102970cfa71");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2107")
    @Test
    @DisplayName("Shifting field boundaries produces distinct canonical hashes")
    void fieldBoundaryShiftChangesHash() {
        WorkRuleCanonical.RuleEntry first = new WorkRuleCanonical.RuleEntry(
                "DEMO-R-0001", 1L, WorkRuleLevel.MUST, WorkRuleRole.ALL, "PROCESS",
                null, null, null, 1, List.of(WorkRulePhase.GENERAL), "ab", "c");
        WorkRuleCanonical.RuleEntry second = new WorkRuleCanonical.RuleEntry(
                "DEMO-R-0001", 1L, WorkRuleLevel.MUST, WorkRuleRole.ALL, "PROCESS",
                null, null, null, 1, List.of(WorkRulePhase.GENERAL), "a", "bc");

        assertThat(WorkRuleCanonical.setHash("DEMO", List.of(first)))
                .isNotEqualTo(WorkRuleCanonical.setHash("DEMO", List.of(second)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2106")
    @Test
    @DisplayName("CRLF vs LF and NFD vs NFC inputs normalize to identical canonical hashes")
    void lineEndingsAndUnicodeNormalizationMatch() {
        String nfcTitle = Normalizer.normalize("테스트 먼저", Normalizer.Form.NFC);
        String nfdTitle = Normalizer.normalize("테스트 먼저", Normalizer.Form.NFD);
        String lfBody = "완료 전에 전체 테스트를 돌린다.\n결과를 VER에 남긴다.";
        String crlfBody = "완료 전에 전체 테스트를 돌린다.\r\n결과를 VER에 남긴다.";
        String crBody = "완료 전에 전체 테스트를 돌린다.\r결과를 VER에 남긴다.";

        WorkRuleCanonical.RuleEntry fromNfcLf = new WorkRuleCanonical.RuleEntry(
                "DEMO-R-0001", 1L, WorkRuleLevel.MUST, WorkRuleRole.ALL, "PROCESS",
                null, null, null, 1, List.of(WorkRulePhase.GENERAL, WorkRulePhase.BEFORE_COMPLETE),
                WorkRuleText.requiredTitle(nfcTitle), WorkRuleText.requiredBody(lfBody));
        WorkRuleCanonical.RuleEntry fromNfdCrlf = new WorkRuleCanonical.RuleEntry(
                "DEMO-R-0001", 1L, WorkRuleLevel.MUST, WorkRuleRole.ALL, "PROCESS",
                null, null, null, 1, List.of(WorkRulePhase.BEFORE_COMPLETE, WorkRulePhase.GENERAL),
                WorkRuleText.requiredTitle(nfdTitle), WorkRuleText.requiredBody(crlfBody));
        WorkRuleCanonical.RuleEntry fromCr = new WorkRuleCanonical.RuleEntry(
                "DEMO-R-0001", 1L, WorkRuleLevel.MUST, WorkRuleRole.ALL, "PROCESS",
                null, null, null, 1, List.of(WorkRulePhase.GENERAL, WorkRulePhase.BEFORE_COMPLETE),
                WorkRuleText.requiredTitle(nfcTitle), WorkRuleText.requiredBody(crBody));

        Sha256 expected = WorkRuleCanonical.setHash("DEMO", List.of(demoRule()));
        assertThat(WorkRuleCanonical.setHash("DEMO", List.of(fromNfcLf))).isEqualTo(expected);
        assertThat(WorkRuleCanonical.setHash("DEMO", List.of(fromNfdCrlf))).isEqualTo(expected);
        assertThat(WorkRuleCanonical.setHash("DEMO", List.of(fromCr))).isEqualTo(expected);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2105")
    @Test
    @DisplayName("Source quote change, sort order change, and rule ordering determinism")
    void quoteAndSortOrderAffectHash() {
        WorkRuleCanonical.RuleEntry noQuote = demoRule();
        WorkRuleCanonical.RuleEntry withQuote = new WorkRuleCanonical.RuleEntry(
                "DEMO-R-0001", 1L, WorkRuleLevel.MUST, WorkRuleRole.ALL, "PROCESS",
                null, "Quoted rule source", null, 1, List.of(WorkRulePhase.GENERAL, WorkRulePhase.BEFORE_COMPLETE),
                "테스트 먼저", "완료 전에 전체 테스트를 돌린다.\n결과를 VER에 남긴다.");
        WorkRuleCanonical.RuleEntry movedOrder = new WorkRuleCanonical.RuleEntry(
                "DEMO-R-0001", 1L, WorkRuleLevel.MUST, WorkRuleRole.ALL, "PROCESS",
                null, null, null, 2, List.of(WorkRulePhase.GENERAL, WorkRulePhase.BEFORE_COMPLETE),
                "테스트 먼저", "완료 전에 전체 테스트를 돌린다.\n결과를 VER에 남긴다.");

        Sha256 base = WorkRuleCanonical.setHash("DEMO", List.of(noQuote));
        assertThat(WorkRuleCanonical.setHash("DEMO", List.of(withQuote))).isNotEqualTo(base);
        assertThat(WorkRuleCanonical.setHash("DEMO", List.of(movedOrder))).isNotEqualTo(base);

        // Input list order does not change canonical set hash (sorted by sort_order, then rule_id)
        WorkRuleCanonical.RuleEntry second = new WorkRuleCanonical.RuleEntry(
                "DEMO-R-0002", 1L, WorkRuleLevel.SHOULD, WorkRuleRole.AUTHOR, "QUALITY",
                null, null, null, 1, List.of(WorkRulePhase.GENERAL), "Second", "Body");
        assertThat(WorkRuleCanonical.setHash("DEMO", List.of(second, noQuote)))
                .isEqualTo(WorkRuleCanonical.setHash("DEMO", List.of(noQuote, second)));
        assertThat(WorkRuleCanonical.totalCanonicalBytes(List.of(
                WorkRuleCanonical.setBytes("DEMO", List.of(noQuote))))).isPositive();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2206")
    @DisplayName("WorkRuleCanonical clamps totalCanonicalBytes at Integer.MAX_VALUE without overflow")
    void canonicalByteTotalClampsAtIntegerMax() {
        byte[] oneMegabyte = new byte[1_000_000];
        List<byte[]> repeated = Collections.nCopies(2_148, oneMegabyte);
        assertThat(WorkRuleCanonical.totalCanonicalBytes(repeated)).isEqualTo(Integer.MAX_VALUE);
        assertThat(WorkRuleCanonical.totalCanonicalBytes(List.of(new byte[10], new byte[25]))).isEqualTo(35);
    }
}
