// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.release;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.FieldSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class RepositorySlugTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7126")
    @ParameterizedTest
    @FieldSource("org.veridger.release.ReleaseOptionVectors#VALID_REPOSITORIES")
    @DisplayName("Accepts owner/name of plain characters")
    void acceptsPlainRepositories(String repository) {
        assertThat(RepositorySlug.require(repository)).isEqualTo(repository);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7127")
    @ParameterizedTest
    @FieldSource("org.veridger.release.ReleaseOptionVectors#INVALID_REPOSITORIES")
    @DisplayName("Refuses segments of dots, other shapes and other characters without repeating the value")
    void refusesOtherForms(String repository) {
        assertThat(RepositorySlug.isValid(repository)).isFalse();
        assertThatThrownBy(() -> RepositorySlug.require(repository))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the repository must have the form owner/name");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7128")
    @Test
    @DisplayName("A missing, empty or overlong value is no repository")
    void refusesMissingAndOverlong() {
        assertThat(RepositorySlug.isValid(null)).isFalse();
        assertThat(RepositorySlug.isValid("")).isFalse();
        assertThat(RepositorySlug.isValid("o/" + "r".repeat(100))).isTrue();
        assertThat(RepositorySlug.isValid("o/" + "r".repeat(101))).isFalse();
    }
}
