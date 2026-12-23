// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class ArchitectureRulesImportTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5961")
    @Test
    @DisplayName("the production classes of a package tree are imported once per JVM and hold no test class")
    void productionClassesAreImportedOnce() {
        JavaClasses first = ArchitectureRules.productionClasses("org.veridger.testing");

        assertThat(ArchitectureRules.productionClasses("org.veridger.testing")).isSameAs(first);
        assertThat(first.contain(Waits.class)).isTrue();
        assertThat(first.contain(ArchitectureRulesImportTest.class)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5962")
    @Test
    @DisplayName("the classes with the tests of a package tree are imported once per JVM, apart from the production classes, and hold the test classes")
    void classesWithTestsAreImportedOnce() {
        JavaClasses first = ArchitectureRules.classesWithTests("org.veridger.testing");

        assertThat(ArchitectureRules.classesWithTests("org.veridger.testing")).isSameAs(first)
                .isNotSameAs(ArchitectureRules.productionClasses("org.veridger.testing"));
        assertThat(first.contain(ArchitectureRulesImportTest.class)).isTrue();
        assertThat(first.contain(Waits.class)).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5963")
    @Test
    @DisplayName("named classes are imported as they are, each time: just those classes")
    void namedClassesAreImportedAsTheyAre() {
        JavaClasses classes = ArchitectureRules.classesOf(Waits.class, ArchitectureRulesImportTest.class);

        assertThat(classes).hasSize(2);
        assertThat(ArchitectureRules.classesOf(Waits.class)).isNotSameAs(ArchitectureRules.classesOf(Waits.class));
    }
}
