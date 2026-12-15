// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.model.GrantPreset;
import org.veridger.domain.rule.Scope;

class GrantPresetTest {

    private static final Instant T0 = Instant.parse("2026-12-15T00:00:00Z");

    @Test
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
    @DisplayName("normalizeNameKey collapses whitespace, trims edges, and lowercases with Locale.ROOT")
    void normalizeNameKey() {
        assertThat(GrantPreset.normalizeNameKey(null)).isEmpty();
        assertThat(GrantPreset.normalizeNameKey("  Impl   Agent\tA  ")).isEqualTo("impl agent a");
        assertThat(GrantPreset.normalizeNameKey("독립  검수자")).isEqualTo("독립 검수자");
    }
}
