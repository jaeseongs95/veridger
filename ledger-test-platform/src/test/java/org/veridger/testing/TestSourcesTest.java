// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The source roots of the tests of a module, read in this module (the working directory of its test JVM). */
@VeridgerKind("UNIT")
class TestSourcesTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5964")
    @Test
    @DisplayName("the test roots are the suites of the module that exist, in the order of their size; a suite the module does not have is left out")
    void theRootsAreTheSuitesThatExist() {
        assertThat(TestSources.javaRoots()).containsExactly(Path.of("src", "test", "java"), Path.of("src", "integrationTest", "java"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5965")
    @Test
    @DisplayName("the main sources come first, then the test roots")
    void theMainSourcesComeFirst() {
        assertThat(TestSources.mainAndTestJavaRoots()).containsExactly(Path.of("src", "main", "java"), Path.of("src", "test", "java"),
                Path.of("src", "integrationTest", "java"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5966")
    @Test
    @DisplayName("the suites are all the sizes of the build")
    void theSuitesAreTheSizesOfTheBuild() {
        assertThat(TestSources.SUITES).containsExactly("test", "integrationTest", "processTest", "repositoryScanTest",
                "systemTest");
    }
}
