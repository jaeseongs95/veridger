// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.IssueRuleLink;
import org.veridger.domain.model.OidcClaimRule;
import org.veridger.domain.rule.OidcClaimMatch;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.Tokens;

/**
 * Boundary and negative-contract tests for work-rule domain value objects, Markdown renderer/header parser,
 * phase/role/enforcement enums, canonical byte overflow clamping, and rule-linked models.
 */
class WorkRuleDomainBoundaryTest {

    @Test
    @DisplayName("WorkRuleMarkdown handles empty snapshots, null digest, malformed headers/UTF-8, and truncated diffs")
    void markdownEmptyHeaderMalformedAndPrefixDiff() {
        assertThat(WorkRuleMarkdown.parseLang("   ")).isEqualTo(WorkRuleMarkdown.LANG_EN);
        assertThat(WorkRuleMarkdown.parseLang(" ko ")).isEqualTo(WorkRuleMarkdown.LANG_KO);

        WorkRuleMarkdown.Snapshot emptySnap = new WorkRuleMarkdown.Snapshot("proj-1", 0L, null, List.of(), List.of());
        String emptyEn = WorkRuleMarkdown.render(emptySnap, "en");
        String emptyKo = WorkRuleMarkdown.render(emptySnap, "ko");
        assertThat(emptyEn).contains("rules_sha256=-", "No active work rules.").endsWith("\n");
        assertThat(emptyKo).contains("rules_sha256=-", "적용 중인 작업 규칙이 없습니다.").endsWith("\n");

        // Multi-rule same-set rendering with overrides and absent optional fields (both EN and KO)
        WorkRuleMarkdown.RuleRow first = new WorkRuleMarkdown.RuleRow(
                "DEMO-R-0001", "DEMO", 1L, WorkRuleLevel.MUST, List.of(WorkRulePhase.GENERAL),
                WorkRuleRole.AUTHOR, "PROCESS", 10, "Base rule", "Base body.", null, null, null);
        WorkRuleMarkdown.RuleRow second = new WorkRuleMarkdown.RuleRow(
                "DEMO-R-0002", "DEMO", 2L, WorkRuleLevel.SHOULD, List.of(WorkRulePhase.BEFORE_COMPLETE),
                WorkRuleRole.ALL, "QUALITY", 20, "Override rule", "Override body.", null, null, "SHR-R-0001");
        WorkRuleMarkdown.Snapshot multiSnap = new WorkRuleMarkdown.Snapshot("proj-1", 2L,
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", List.of(), List.of(first, second));
        String multiEn = WorkRuleMarkdown.render(multiSnap, "en");
        String multiKo = WorkRuleMarkdown.render(multiSnap, "ko");
        assertThat(multiEn).contains("## DEMO\n", "- Overrides: `SHR-R-0001`").doesNotContain("- ADR:", "#### Source Quote");
        assertThat(multiKo).contains("## DEMO\n", "- 대체(overrides): `SHR-R-0001`").doesNotContain("#### 출처 인용");

        // Header presence and lang extraction boundaries
        assertThat(WorkRuleMarkdown.hasHeader(null)).isFalse();
        assertThat(WorkRuleMarkdown.hasHeader(new byte[0])).isFalse();
        assertThat(WorkRuleMarkdown.hasHeader("<!-- veridger:work-rules unclosed".getBytes(StandardCharsets.UTF_8)))
                .isFalse();

        assertThat(WorkRuleMarkdown.headerLang(null)).isEmpty();
        assertThat(WorkRuleMarkdown.headerLang(new byte[0])).isEmpty();
        assertThat(WorkRuleMarkdown.headerLang(new byte[] { (byte) 0xFF, (byte) 0xFE })).isEmpty();
        assertThat(WorkRuleMarkdown.headerLang("# plain heading\n".getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(WorkRuleMarkdown.headerLang("<!-- veridger:work-rules lang=en\n".getBytes(StandardCharsets.UTF_8)))
                .isEmpty();
        assertThat(WorkRuleMarkdown.headerLang("<!-- veridger:work-rules project=p1 -->\n"
                .getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(WorkRuleMarkdown.headerLang("<!-- veridger:work-rules project=p1 lang=ja -->\n"
                .getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(WorkRuleMarkdown.headerLang("<!-- veridger:work-rules project=p1 lang=ko -->\r\nbody"
                .getBytes(StandardCharsets.UTF_8))).contains("ko");
        assertThat(WorkRuleMarkdown.headerLang("<!-- veridger:work-rules project=p1 lang=en -->"
                .getBytes(StandardCharsets.UTF_8))).contains("en");

        // Prefix truncation diff reports the line immediately after the shared prefix
        byte[] shorter = "line1\nline2\n".getBytes(StandardCharsets.UTF_8);
        byte[] longer = "line1\nline2\nline3\n".getBytes(StandardCharsets.UTF_8);
        assertThat(WorkRuleMarkdown.firstDiffLine(shorter, longer)).isEqualTo(3);
        assertThat(WorkRuleMarkdown.firstDiffLine(longer, shorter)).isEqualTo(3);
    }

    @Test
    @DisplayName("WorkRuleText enforces required/blank/length bounds and field-specific reason validation")
    void textValidationBoundaries() {
        assertThatThrownBy(() -> WorkRuleText.requiredTitle(null))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "title", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> WorkRuleText.requiredTitle("   \t  "))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "title", ValidationReason.REQUIRED));

        assertThatThrownBy(() -> WorkRuleText.requiredBody(null))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "body", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> WorkRuleText.requiredBody("  \n  "))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "body", ValidationReason.REQUIRED));

        assertThat(WorkRuleText.optionalSourceQuote(null)).isNull();
        assertThat(WorkRuleText.optionalSourceQuote("   ")).isNull();
        assertThat(WorkRuleText.optionalAdrRef(null)).isNull();

        assertThatThrownBy(() -> WorkRuleText.requiredSetName(null))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "name", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> WorkRuleText.requiredSetName("  "))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "name", ValidationReason.REQUIRED));

        assertThatThrownBy(() -> WorkRuleText.requiredReason("reason", null))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.code()).isEqualTo(ValidationCode.REASON_INVALID));
        assertThatThrownBy(() -> WorkRuleText.requiredReason("reason", "x".repeat(WorkRuleText.MAX_REASON + 1)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.code()).isEqualTo(ValidationCode.REASON_INVALID));
        assertThat(WorkRuleText.optionalWaivedReason("   ")).isNull();
    }

    @Test
    @DisplayName("WorkRulePhase rejects null/empty/blank inputs and normalizes blank CSV slots in decode")
    void phaseValidationAndDecodeBoundaries() {
        assertThatThrownBy(() -> WorkRulePhase.canonicalRequired(null))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "phases", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> WorkRulePhase.canonicalRequired(List.of()))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "phases", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> WorkRulePhase.canonicalRequired(Arrays.asList(WorkRulePhase.GENERAL, null)))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "phases", ValidationReason.REQUIRED));

        assertThatThrownBy(() -> WorkRulePhase.parseRequired(null))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "phases", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> WorkRulePhase.parseRequired(List.of()))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "phases", ValidationReason.REQUIRED));

        assertThatThrownBy(() -> WorkRulePhase.decode(null))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "phases", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> WorkRulePhase.decode("   "))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "phases", ValidationReason.REQUIRED));
        assertThat(WorkRulePhase.decode("BEFORE_RELEASE, , GENERAL,"))
                .containsExactly(WorkRulePhase.GENERAL, WorkRulePhase.BEFORE_RELEASE);
    }

    @Test
    @DisplayName("WorkRuleRole author applicability and role filter matching honor ALL wildcard and exclusivity")
    void roleApplicabilityAndFilterMatrix() {
        assertThat(WorkRuleRole.AUTHOR.appliesToAuthor()).isTrue();
        assertThat(WorkRuleRole.ALL.appliesToAuthor()).isTrue();
        assertThat(WorkRuleRole.REVIEWER.appliesToAuthor()).isFalse();

        assertThat(WorkRuleRole.AUTHOR.matchesFilter(null)).isTrue();
        assertThat(WorkRuleRole.REVIEWER.matchesFilter(null)).isTrue();
        assertThat(WorkRuleRole.ALL.matchesFilter(WorkRuleRole.AUTHOR)).isTrue();
        assertThat(WorkRuleRole.ALL.matchesFilter(WorkRuleRole.REVIEWER)).isTrue();
        assertThat(WorkRuleRole.AUTHOR.matchesFilter(WorkRuleRole.AUTHOR)).isTrue();
        assertThat(WorkRuleRole.AUTHOR.matchesFilter(WorkRuleRole.REVIEWER)).isFalse();
        assertThat(WorkRuleRole.REVIEWER.matchesFilter(WorkRuleRole.REVIEWER)).isTrue();
        assertThat(WorkRuleRole.REVIEWER.matchesFilter(WorkRuleRole.AUTHOR)).isFalse();
        assertThat(Tokens.parse("role", "AUTHOR", WorkRuleRole.values())).isEqualTo(WorkRuleRole.AUTHOR);
    }

    @Test
    @DisplayName("WorkRuleId, WorkRuleProposalId, WorkRuleSetCode handle null inputs and custom field names")
    void identifierNullAndFieldValidation() {
        assertThatThrownBy(() -> WorkRuleId.of(null))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertSingleReason(e, "rule_id", ValidationReason.WORK_RULE_ID_FORMAT));
        assertThatThrownBy(() -> WorkRuleId.of("overrides_rule_id", null))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertSingleReason(e, "overrides_rule_id", ValidationReason.WORK_RULE_ID_FORMAT));
        assertThatThrownBy(() -> WorkRuleId.of("overrides_rule_id", "INVALID"))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertSingleReason(e, "overrides_rule_id", ValidationReason.WORK_RULE_ID_FORMAT));
        assertThat(WorkRuleId.of("overrides_rule_id", "DEMO-R-0001").value()).isEqualTo("DEMO-R-0001");
        assertThat(WorkRuleId.parse(null)).isEmpty();

        assertThatThrownBy(() -> WorkRuleProposalId.of(null))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertSingleReason(e, "proposal_id", ValidationReason.WORK_RULE_PROPOSAL_ID_FORMAT));
        assertThat(WorkRuleProposalId.of("DEMO-P-0001").value()).isEqualTo("DEMO-P-0001");
        assertThat(WorkRuleProposalId.parse(null)).isEmpty();
        assertThat(WorkRuleProposalId.parse("DEMO-R-0001")).isEmpty();

        assertThatThrownBy(() -> WorkRuleSetCode.of((String) null))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertSingleReason(e, "set_code", ValidationReason.MUST_MATCH));
        assertThat(WorkRuleSetCode.parse(null)).isEmpty();
        assertThat(WorkRuleSetCode.parse("VALID_1")).contains(WorkRuleSetCode.of("VALID_1"));
    }

    @Test
    @DisplayName("RulesEnforce and work-rule state/kind enums implement closed Token parsing and fail-closed lookup")
    void rulesEnforceAndEnumTokens() {
        assertThat(RulesEnforce.CHECK.requiresAck()).isTrue();
        assertThat(RulesEnforce.find(null)).isEmpty();
        assertThat(RulesEnforce.find("  ")).isEmpty();
        assertThat(RulesEnforce.find(" ACK ")).contains(RulesEnforce.ACK);
        assertThat(RulesEnforce.find("UNKNOWN")).isEmpty();
        assertThat(RulesEnforce.parseStored("   ")).isEqualTo(RulesEnforce.NONE);

        assertThat(Tokens.parse("enforce", "CHECK", RulesEnforce.values())).isEqualTo(RulesEnforce.CHECK);
        assertThat(Tokens.parse("state", "PENDING", WorkRuleProposalState.values()))
                .isEqualTo(WorkRuleProposalState.PENDING);
        assertThat(Tokens.parse("state", "RETIRED", WorkRuleSetState.values())).isEqualTo(WorkRuleSetState.RETIRED);
        assertThat(Tokens.parse("kind", "SHARED", WorkRuleSetKind.values())).isEqualTo(WorkRuleSetKind.SHARED);
    }

    @Test
    @DisplayName("WorkRuleCanonical clamps totalCanonicalBytes at Integer.MAX_VALUE without overflow")
    void canonicalByteTotalClampsAtIntegerMax() {
        byte[] oneMegabyte = new byte[1_000_000];
        List<byte[]> repeated = Collections.nCopies(2_148, oneMegabyte);
        assertThat(WorkRuleCanonical.totalCanonicalBytes(repeated)).isEqualTo(Integer.MAX_VALUE);
        assertThat(WorkRuleCanonical.totalCanonicalBytes(List.of(new byte[10], new byte[25]))).isEqualTo(35);
    }

    @Test
    @DisplayName("OidcClaimRule enforces 0..1 protected flag and exact-only protection, IssueRuleLink 2-arg ctor defaults createdBy")
    void oidcClaimRuleAndIssueRuleLinkBoundaries() {
        assertThatThrownBy(() -> new OidcClaimRule("ref", OidcClaimMatch.EXACT, "refs/heads/main", -1))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertSingleReason(e, "protected_condition", ValidationReason.OUT_OF_RANGE));
        assertThatThrownBy(() -> new OidcClaimRule("ref", OidcClaimMatch.EXACT, "refs/heads/main", 2))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertSingleReason(e, "protected_condition", ValidationReason.OUT_OF_RANGE));

        assertThat(new OidcClaimRule("ref", OidcClaimMatch.EXACT, "refs/heads/main", 1).isProtected()).isTrue();
        assertThat(new OidcClaimRule("ref", OidcClaimMatch.EXACT, "refs/heads/main", 0).isProtected()).isFalse();
        assertThat(new OidcClaimRule("ref", OidcClaimMatch.GLOB, "refs/heads/*", 1).isProtected()).isFalse();

        IssueRuleLink link = new IssueRuleLink(IssueId.of("DEMO-I-0001"), WorkRuleId.of("DEMO-R-0001"));
        assertThat(link.createdBy()).isNull();
        assertThat(link.historyId()).isEqualTo("DEMO-I-0001|DEMO-R-0001");
    }

    private static void assertSingleReason(ValidationException e, String field, ValidationReason reason) {
        assertThat(e.issues()).hasSize(1);
        assertThat(e.issues().getFirst().path()).isEqualTo(field);
        assertThat(e.issues().getFirst().reason()).isEqualTo(reason);
    }
}
