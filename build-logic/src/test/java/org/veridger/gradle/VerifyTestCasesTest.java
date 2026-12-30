// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.gradle.api.GradleException;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class VerifyTestCasesTest {

    @TempDir
    Path tmp;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8675")
    @Test
    @DisplayName("the task fails on the manifest of a test file of the pages with a test without a number, and names that test")
    void theTaskFailsOnAnUnnumberedTestOfThePages() throws IOException {
        Path manifest = Files.write(tmp.resolve("admin-web-manifest.ndjson"), List.of(
                "{\"format_version\":3,\"kind\":\"header\",\"tool\":\"veridger-vitest-reporter\",\"suite\":\"admin-web\"}",
                "{\"format_version\":3,\"kind\":\"test\",\"name\":\"frontend/test/a.test.tsx > bare\",\"case_ids\":[],\"framework\":\"vitest\"}"));
        var task = ProjectBuilder.builder().withProjectDir(tmp.toFile()).build().getTasks()
                .register("verifyTestCases", VerifyTestCases.class).get();
        task.getManifests().from(manifest.toFile());

        assertThatThrownBy(task::verify).isInstanceOf(GradleException.class)
                .hasMessageContaining("frontend/test/a.test.tsx > bare");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8295")
    @Test
    @DisplayName("a test of a manifest without the number of a test case is named, and the tests with a number and the header are not")
    void aTestWithoutACaseIsNamed() {
        assertThat(VerifyTestCases.testsWithoutCase(List.of(
                "{\"format_version\":3,\"kind\":\"header\",\"tool\":\"t\",\"suite\":\"java\"}",
                "{\"format_version\":3,\"kind\":\"test\",\"name\":\"a.T.numbered()\",\"case_kind\":\"UNIT\",\"case_ids\":[\"SHOP-TC-UNIT-0001\"]}",
                "{\"format_version\":3,\"kind\":\"test\",\"name\":\"a.T.bare()\",\"case_kind\":\"UNIT\",\"case_ids\":[]}")))
                .containsExactly("a.T.bare()");
    }
}
