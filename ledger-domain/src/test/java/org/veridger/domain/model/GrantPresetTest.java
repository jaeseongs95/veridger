// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.text.Normalizer;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.rule.Scope;

/** The presets of the grants. */
class GrantPresetTest {

    private static final Instant T0 = Instant.parse("2026-12-15T00:00:00Z");

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.GrantPresetTest.canonicalOrderAndSensitiveFlags()")
    @DisplayName("GrantPreset canonicalizes assignable scope order, deduplicates, and reports sensitive scopes accurately")
    void canonicalOrderAndSensitiveFlags() {
        GrantPreset preset = new GrantPreset("p1", "Reviewer", "Independent audit",
                List.of(Scope.RULE_PUBLISH, Scope.READ, Scope.VERIFY, Scope.READ, Scope.ISSUE),
                30, 1L, T0, T0);

        // Bundled legacy Scope.ISSUE is filtered out; remaining scopes follow Scope.assignable() order
        assertThat(preset.scopes()).containsExactly(Scope.READ, Scope.VERIFY, Scope.RULE_PUBLISH);
        assertThat(preset.scopeTokens()).containsExactly("read", "verify", "rule_publish");
        assertThat(preset.scopeTokensCsv()).isEqualTo("read,verify,rule_publish");
        assertThat(preset.scopeCount()).isEqualTo(3);
        assertThat(preset.hasSensitiveScopes()).isTrue();
        assertThat(preset.hasVerify()).isTrue();
        assertThat(preset.hasRulePublish()).isTrue();
        assertThat(preset.hasRulePropose()).isFalse();
        assertThat(preset.hasTestReview()).isFalse();

        GrantPreset safe = new GrantPreset("p2", "Read Only", null, List.of(Scope.READ, Scope.ISSUE_CREATE),
                null, 1L, T0, T0);
        assertThat(safe.hasSensitiveScopes()).isFalse();
        assertThat(safe.hasVerify()).isFalse();
        assertThat(safe.hasTestReview()).isFalse();
        assertThat(safe.hasRulePublish()).isFalse();
        assertThat(safe.hasRulePropose()).isFalse();

        GrantPreset proposeOnly = new GrantPreset("p3", "Proposer", null, List.of(Scope.RULE_PROPOSE), null, 1L, T0, T0);
        assertThat(proposeOnly.hasSensitiveScopes()).isTrue();
        assertThat(proposeOnly.hasRulePropose()).isTrue();

        GrantPreset testRevOnly = new GrantPreset("p4", "Test Rev", null, List.of(Scope.TEST_REVIEW), null, 1L, T0, T0);
        assertThat(testRevOnly.hasSensitiveScopes()).isTrue();
        assertThat(testRevOnly.hasTestReview()).isTrue();

        GrantPreset empty = new GrantPreset("p5", "Empty", null, List.of(), null, 1L, T0, T0);
        assertThat(empty.scopes()).isEmpty();
        assertThat(empty.hasSensitiveScopes()).isFalse();
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.GrantPresetTest.normalizeNameKey()")
    @DisplayName("normalizeNameKey applies NFC, collapses Unicode whitespace, trims edges, and lowercases with Locale.ROOT")
    void normalizeNameKey() {
        assertThat(GrantPreset.normalizeNameKey(null)).isEmpty();
        assertThat(GrantPreset.normalizeNameKey("  Impl   Agent\tA  ")).isEqualTo("impl agent a");
        assertThat(GrantPreset.normalizeNameKey("독립  검수자")).isEqualTo("독립 검수자");
        // Fullwidth space (U+3000) and non-breaking space (U+00A0) collapse identically to ASCII space
        assertThat(GrantPreset.normalizeNameKey("구현\u3000에이전트")).isEqualTo("구현 에이전트");
        assertThat(GrantPreset.normalizeNameKey("\u00A0구현\u00A0\u3000에이전트\u3000")).isEqualTo("구현 에이전트");
        assertThat(GrantPreset.normalizeNameKey("\u00A0\u3000")).isEmpty();
        // Unicode NFD decomposes to the same normalized key as NFC
        String hangulNfd = Normalizer.normalize("구현 에이전트", Normalizer.Form.NFD);
        assertThat(hangulNfd).isNotEqualTo("구현 에이전트");
        assertThat(GrantPreset.normalizeNameKey(hangulNfd)).isEqualTo("구현 에이전트");
        assertThat(GrantPreset.normalizeNameKey("E\u0301clair")).isEqualTo(GrantPreset.normalizeNameKey("\u00C9clair"));
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.GrantPresetTest.unicodeWhitespaceAndDisallowedCodePoints()")
    @DisplayName("stripUnicodeWhitespace and firstDisallowedCodePoint enforce clean single-line Unicode text")
    void unicodeWhitespaceAndDisallowedCodePoints() {
        assertThat(GrantPreset.stripUnicodeWhitespace(null)).isEmpty();
        assertThat(GrantPreset.stripUnicodeWhitespace("")).isEmpty();
        assertThat(GrantPreset.stripUnicodeWhitespace("\u00A0\u3000Alpha\u3000\u00A0")).isEqualTo("Alpha");
        assertThat(GrantPreset.stripUnicodeWhitespace("\u00A0\u202F")).isEmpty();

        // Valid ASCII, Hangul, accented Latin, and supplementary plane characters pass
        assertThat(GrantPreset.firstDisallowedCodePoint(null)).isEmpty();
        assertThat(GrantPreset.firstDisallowedCodePoint("구현 에이전트 v1.0 (\uD83D\uDD12)")).isEmpty();

        // Disallowed categories: Cc, Cf (ZWSP, BiDi RLO, BOM), Cs (lone surrogate), Co, Cn, Zl, Zp
        assertThat(GrantPreset.firstDisallowedCodePoint("a\tb")).hasValue('\t');
        assertThat(GrantPreset.firstDisallowedCodePoint("a\nb")).hasValue('\n');
        assertThat(GrantPreset.firstDisallowedCodePoint("a\u200Bb")).hasValue(0x200B);
        assertThat(GrantPreset.firstDisallowedCodePoint("\u202EAdmin")).hasValue(0x202E);
        assertThat(GrantPreset.firstDisallowedCodePoint("\uFEFFAdmin")).hasValue(0xFEFF);
        assertThat(GrantPreset.firstDisallowedCodePoint("a\uD800b")).hasValue(0xD800);
        assertThat(GrantPreset.firstDisallowedCodePoint("a\uE000b")).hasValue(0xE000);
        assertThat(GrantPreset.firstDisallowedCodePoint("a\u0378b")).hasValue(0x0378);
        assertThat(GrantPreset.firstDisallowedCodePoint("a\u2028b")).hasValue(0x2028);
        assertThat(GrantPreset.firstDisallowedCodePoint("a\u2029b")).hasValue(0x2029);
    }
}
