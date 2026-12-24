// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.text.Normalizer;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.Expect;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.Scope;

/** The presets of the grants. */
@VeridgerKind("UNIT")
class GrantPresetTest {

    private static final Instant T0 = Instant.parse("2026-12-15T00:00:00Z");

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2861")
    @DisplayName("GrantPreset canonicalizes assignable scope order, deduplicates, and reports sensitive scopes accurately")
    void canonicalOrderAndSensitiveFlags() {
        GrantPreset preset = new GrantPreset("p1", "Reviewer", "Independent audit",
                List.of(Scope.RULE_PUBLISH, Scope.READ, Scope.VERIFY, Scope.READ, Scope.ISSUE_CREATE),
                30, 1L, T0, T0);

        // the scopes follow the order of Scope.assignable()
        assertThat(preset.scopes()).containsExactly(Scope.READ, Scope.ISSUE_CREATE, Scope.VERIFY, Scope.RULE_PUBLISH);
        assertThat(preset.scopeTokens()).containsExactly("read", "issue_create", "verify", "rule_publish");
        assertThat(preset.scopeTokensCsv()).isEqualTo("read,issue_create,verify,rule_publish");
        assertThat(preset.scopeCount()).isEqualTo(4);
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
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2862")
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
        assertThat(GrantPreset.normalizeNameKey("E\u0301clair")).isEqualTo(GrantPreset.normalizeNameKey("Éclair"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7761")
    @Test
    @DisplayName("the compatibility forms of a letter are one name; look-alike letters of different scripts are different names")
    void compatibilityFormsAreOneName() {
        assertThat(GrantPreset.normalizeNameKey("Ａｄｍｉｎ１")).isEqualTo("admin1");
        assertThat(GrantPreset.normalizeNameKey("oﬃce")).isEqualTo("office");
        assertThat(GrantPreset.normalizeNameKey("ｶﾞ")).isEqualTo("ガ");
        String cyrillicA = Character.toString(0x0430);
        assertThat(GrantPreset.normalizeNameKey(cyrillicA + "dmin")).isEqualTo(cyrillicA + "dmin").isNotEqualTo("admin");
    }

    private static ValidationIssue refusal(String name, String description) {
        return catchThrowableOfType(ValidationException.class,
                () -> new GrantPreset("p", name, description, List.of(Scope.READ), 1, 1L, T0, T0)).issues().getFirst();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7762")
    @Test
    @DisplayName("a preset cannot be built with a name, a description or an expiry that a caller may not give")
    void thePresetChecksItsOwnValues() {
        GrantPreset preset = new GrantPreset("p", "\u00A0Re\u0301viewer ", " \u3000", List.of(Scope.READ), 3650, 1L, T0, T0);
        assertThat(preset.name()).isEqualTo("Réviewer");
        assertThat(preset.description()).isNull();

        assertThat(refusal(Character.toString(0x3164), "d").reason()).isEqualTo(ValidationReason.REQUIRED);
        assertThat(refusal("\u202Ename", "d").reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        assertThat(refusal("n".repeat(81), "d").reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
        assertThat(refusal("name", "a\tb").path()).isEqualTo("description");
        assertThat(refusal("name", "d".repeat(241)).reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
        for (int days : new int[] {0, 3651}) {
            ValidationIssue issue = Expect.brokenRules(new GrantPreset("p", "name", "d", List.of(Scope.READ), days, 1L, T0, T0)).getFirst();
            assertThat(issue.path()).isEqualTo("defaultExpiryDays");
            assertThat(issue.reason()).isEqualTo(ValidationReason.OUT_OF_RANGE);
            assertThat(issue.reasonArgs()).containsExactly("1", "3650");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7763")
    @Test
    @DisplayName("a missing scope in the list is a refusal of the scopes, not a failure of the program")
    void aMissingScopeIsRefused() {
        Scope[] second = new Scope[2];
        second[1] = Scope.READ;
        assertThat(Expect.invalid(() -> new GrantPreset("p", "name", null, Arrays.asList(second), null, 1L, T0, T0)))
                .isInstanceOfSatisfying(ValidationException.class, failure -> assertThat(failure.issues())
                        .containsExactly(new ValidationIssue("scopes", ValidationReason.REQUIRED, List.of())));
    }
}
