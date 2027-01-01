// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.servertool.deploy.HostCommands.CommandResult;

@VeridgerKind("UNIT")
class WindowsToolsTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWB06")
    @Test
    @DisplayName("a system tool is run only below an absolute SystemRoot: without one, or with a relative one, nothing is started")
    void noToolIsRunWithoutAnAbsoluteSystemRoot(@TempDir Path temp) {
        List<List<String>> started = new ArrayList<>();
        HostCommands commands = spec -> {
            started.add(spec.arguments());
            return new CommandResult(0, "", "", false);
        };

        for (MockEnvironment environment : List.of(new MockEnvironment(), new MockEnvironment().withProperty("SystemRoot", ""),
                new MockEnvironment().withProperty("SystemRoot", "Windows"))) {
            assertThat(WindowsTools.systemDirectory(environment)).isEmpty();
            assertThatThrownBy(() -> new WindowsTools(commands, environment).takeOwnership(temp.resolve("file")))
                    .isInstanceOf(IOException.class).hasMessageContaining("SystemRoot");
        }

        assertThat(started).isEmpty();
        assertThat(WindowsTools.systemDirectory(new MockEnvironment().withProperty("SystemRoot", temp.toString())))
                .contains(temp.resolve("System32"));
    }
}
