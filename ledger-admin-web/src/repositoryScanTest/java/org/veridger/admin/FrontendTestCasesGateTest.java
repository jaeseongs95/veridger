// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The build holds the tests of the pages to the rule of the Java tests: each names a test case. */
@VeridgerKind("UNIT")
class FrontendTestCasesGateTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8676")
    @Test
    @DisplayName("verifyTestCases of the admin web reads the list that the tests of the pages write, after they ran")
    void theListOfThePagesIsVerified() throws IOException {
        String script = Files.readString(Path.of("build.gradle.kts"), StandardCharsets.UTF_8).replace("\r\n", "\n");

        assertThat(script).contains("\"VERIDGER_MANIFEST_OUT\" to frontendManifest.path")
                .containsPattern("tasks\\.named<VerifyTestCases>\\(\"verifyTestCases\"\\) \\{\n"
                        + "    manifests\\.from\\(frontendManifest\\)\n    dependsOn\\(frontendTest\\)\n}");
    }
}
