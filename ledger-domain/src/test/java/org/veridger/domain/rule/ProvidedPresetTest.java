// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The sets of permissions that the product offers. */
@VeridgerKind("UNIT")
class ProvidedPresetTest {

    /** The permissions that no preset gives: the owner chooses them one by one. */
    private static final Set<Scope> CHOSEN_ALONE = EnumSet.of(Scope.RULE_PROPOSE, Scope.RULE_PUBLISH);

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7770")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7771")
    @Test
    @DisplayName("the viewer reads, the author does everything but judge and rule, and the reviewer judges without editing the work")
    void theThreePresets() {
        assertThat(ProvidedPreset.VIEW.scopes()).containsExactly(Scope.READ);
        assertThat(EnumSet.complementOf(EnumSet.copyOf(ProvidedPreset.AUTHOR.scopes()))).containsExactly(Scope.VERIFY,
                Scope.TEST_REVIEW, Scope.RULE_PROPOSE, Scope.RULE_PUBLISH);
        assertThat(ProvidedPreset.REVIEW.scopes()).containsExactlyInAnyOrder(Scope.READ, Scope.VERIFY, Scope.TEST_REVIEW,
                Scope.ISSUE_CREATE, Scope.VERIFICATION_REC);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7772")
    @ParameterizedTest
    @EnumSource(ProvidedPreset.class)
    @DisplayName("a choice is a preset only when it has exactly its permissions, in any order: one more or one less is another choice")
    void aChoiceIsAPresetOnlyWhenItIsTheSame(ProvidedPreset preset) {
        List<Scope> reversed = preset.scopes().reversed();
        assertThat(ProvidedPreset.matching(reversed)).contains(preset);

        List<Scope> more = new ArrayList<>(reversed);
        more.add(Scope.RULE_PROPOSE);
        assertThat(ProvidedPreset.matching(more)).isEmpty();
        assertThat(ProvidedPreset.matching(reversed.subList(1, reversed.size()))).isNotEqualTo(Optional.of(preset));
        List<Scope> swapped = new ArrayList<>(reversed);
        swapped.set(0, Scope.RULE_PUBLISH);
        assertThat(ProvidedPreset.matching(swapped)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7773")
    @Test
    @DisplayName("no permission at all is no preset, and the tokens of a preset are given in its order")
    void nothingIsNoPreset() {
        assertThat(ProvidedPreset.matching(List.of())).isEmpty();
        assertThat(ProvidedPreset.REVIEW.scopeTokensCsv()).isEqualTo("read,issue_create,verification_record,verify,test_review");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7774")
    @ParameterizedTest
    @EnumSource(ProvidedPreset.class)
    @DisplayName("a preset names each of its permissions once, in the order of the choices")
    void inTheOrderOfTheChoices(ProvidedPreset preset) {
        assertThat(preset.scopes()).containsExactlyElementsOf(
                Scope.assignable().stream().filter(preset.scopes()::contains).toList());
    }
}
