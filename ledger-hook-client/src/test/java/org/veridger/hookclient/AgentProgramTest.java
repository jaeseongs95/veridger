// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.BroadAccess;

/** The copy of the client that the agents run. */
@VeridgerKind("UNIT")
class AgentProgramTest {

    private final ClientSetup setup;
    private final AgentProgram program;
    private final Path plugin;

    AgentProgramTest(@TempDir Path dir) throws IOException {
        setup = ClientSetup.in(dir, ClientSetup.placeholderJars(dir));
        program = new AgentProgram(setup.environment());
        plugin = setup.environment().clientJar();
    }

    private Path residentBeside(Path client) {
        return client.resolveSibling(ResidentJar.FILE_NAME);
    }

    private List<String> files() throws IOException {
        try (Stream<Path> files = Files.list(program.jar().getParent())) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8005")
    @Test
    @DisplayName("the copy is the client and the program next to it, of the owner alone and in the home folder, and nothing else")
    void theCopyIsWhole() throws IOException {
        program.install();

        assertThat(program.jar()).isEqualTo(setup.home().resolve(".veridger/agent").resolve(plugin.getFileName()))
                .hasSameBinaryContentAs(plugin);
        assertThat(residentBeside(program.jar())).hasSameBinaryContentAs(residentBeside(plugin));
        assertThat(files()).containsExactlyInAnyOrder(plugin.getFileName().toString(), ResidentJar.FILE_NAME);
        assertThat(BroadAccess.ownerOnly(program.jar())).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8006")
    @Test
    @DisplayName("a start brings a copy that is there to its own release, and makes none where no agent was given one")
    void aStartKeepsTheCopyUpToDate() throws IOException {
        program.refresh();
        assertThat(program.jar().getParent()).doesNotExist();

        program.install();
        Files.writeString(plugin, "the client of the next release");
        Files.writeString(residentBeside(plugin), "the program of the next release");
        program.refresh();

        assertThat(program.jar()).hasContent("the client of the next release");
        assertThat(residentBeside(program.jar())).hasContent("the program of the next release");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8007")
    @Test
    @DisplayName("a copy that an agent runs does not stop a start: the copy stays whole, and a start after the agent has ended brings it to the release")
    void aCopyInUseIsLeftAlone() throws IOException {
        program.install();
        String before = Files.readString(plugin);
        Files.writeString(plugin, "the client of the next release");

        // as the JVM of the agent holds it: some file systems let it be replaced and some do not
        try (RandomAccessFile running = new RandomAccessFile(program.jar().toFile(), "r")) {
            assertThat(running.length()).isPositive();
            program.refresh();
            assertThat(Files.readString(program.jar())).isIn(before, "the client of the next release");
            assertThat(files()).as("no part of a copy is left").hasSize(2);
        }

        program.refresh();
        assertThat(program.jar()).hasContent("the client of the next release");
    }
}
