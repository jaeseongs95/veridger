// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The sets of permissions that the product offers. */
class ProvidedPresetTest {

    /** The permissions that no preset gives: the owner chooses them one by one. */
    private static final Set<Scope> CHOSEN_ALONE = EnumSet.of(Scope.RULE_PROPOSE, Scope.RULE_PUBLISH);

    @Test
    @DisplayName("every permission is in a preset or is one that is chosen alone, so a new permission has to be put somewhere")
    void everyScopeIsClassified() {
        Set<Scope> given = EnumSet.noneOf(Scope.class);
        for (ProvidedPreset preset : ProvidedPreset.values()) {
            given.addAll(preset.scopes());
        }
        assertThat(given).doesNotContainAnyElementsOf(CHOSEN_ALONE);
        assertThat(EnumSet.complementOf(EnumSet.copyOf(given))).isEqualTo(CHOSEN_ALONE);
    }

    @Test
    @DisplayName("the viewer reads, the author does everything but judge and rule, and the reviewer judges without editing the work")
    void theThreePresets() {
        assertThat(ProvidedPreset.VIEW.scopes()).containsExactly(Scope.READ);
        assertThat(EnumSet.complementOf(EnumSet.copyOf(ProvidedPreset.AUTHOR.scopes()))).containsExactly(Scope.VERIFY,
                Scope.TEST_REVIEW, Scope.RULE_PROPOSE, Scope.RULE_PUBLISH);
        assertThat(ProvidedPreset.REVIEW.scopes()).containsExactlyInAnyOrder(Scope.READ, Scope.VERIFY, Scope.TEST_REVIEW,
                Scope.ISSUE_CREATE, Scope.VERIFICATION_REC);
    }

    @ParameterizedTest
    @EnumSource(ProvidedPreset.class)
    @DisplayName("a preset names each of its permissions once, in the order of the choices")
    void inTheOrderOfTheChoices(ProvidedPreset preset) {
        assertThat(preset.scopes()).containsExactlyElementsOf(
                Scope.assignable().stream().filter(preset.scopes()::contains).toList());
    }
}
