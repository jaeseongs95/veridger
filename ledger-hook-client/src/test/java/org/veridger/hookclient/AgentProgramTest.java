// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.FileSystemException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.PathGuards;
import org.veridger.testing.BroadAccess;
import org.veridger.testing.DirectoryLinks;
import org.veridger.testing.files.FaultFileSystem;
import org.veridger.testing.files.FaultFileSystem.Operation;

/** The copy of the client that the agents run. */
@VeridgerKind("UNIT")
class AgentProgramTest {

    private final ClientSetup setup;
    private final AgentProgram program;
    private final Path plugin;

    AgentProgramTest(@TempDir Path dir) throws IOException {
        setup = ClientSetup.in(dir, ClientSetup.placeholderJars(dir));
        program = AgentProgram.of(setup.environment());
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8080")
    @Test
    @DisplayName("a program that cannot be replaced keeps the client of its release next to it, so that the two copies always work together; "
            + "a later start brings both to the release")
    void theTwoCopiesStayOfOneRelease() throws IOException {
        program.install();
        String client = Files.readString(plugin);
        String resident = Files.readString(residentBeside(plugin));
        Files.writeString(plugin, "the client of the next release");
        Files.writeString(residentBeside(plugin), "the program of the next release");
        FaultFileSystem programInUse = new FaultFileSystem(FileSystems.getDefault())
                .failing(Operation.MOVE, file -> file.getFileName().toString().startsWith(ResidentJar.FILE_NAME));

        new AgentProgram(setup.environment(), programInUse.wrap(setup.home())).refresh();

        assertThat(program.jar()).hasContent(client);
        assertThat(residentBeside(program.jar())).hasContent(resident);
        assertThat(files()).as("no part of a copy is left").hasSize(2);

        program.refresh();
        assertThat(program.jar()).hasContent("the client of the next release");
        assertThat(residentBeside(program.jar())).hasContent("the program of the next release");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8081")
    @Test
    @DisplayName("a first copy that cannot be made fails with its own reason, and a part of it that cannot be deleted is told with it")
    void theReasonOfAFailedCopyIsKept() {
        FaultFileSystem full = new FaultFileSystem(FileSystems.getDefault()).failing(Operation.MOVE, _ -> true)
                .failing(Operation.DELETE, _ -> true);

        assertThatThrownBy(() -> new AgentProgram(setup.environment(), full.wrap(setup.home())).install())
                .hasMessage("simulated MOVE failure")
                .satisfies(failure -> assertThat(failure.getSuppressed()).extracting(Throwable::getMessage)
                        .containsExactly("simulated DELETE failure"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8082")
    @Test
    @DisplayName("a copy that another account can change, or that is a link, is refused and stays as it is")
    void aCopyThatIsNotOwnIsRefused() throws IOException {
        assumeTrue(BroadAccess.supported(setup.home()), "another account is kept out by permissions or ACLs");
        program.install();
        Files.writeString(residentBeside(plugin), "the program of the next release");
        Path copy = residentBeside(program.jar());
        BroadAccess.open(copy);

        assertThatThrownBy(program::install).isInstanceOf(FileSystemException.class).hasMessageContaining("another account can change it");

        Files.delete(copy);
        Path outside = Files.createDirectory(setup.home().resolve("outside"));
        DirectoryLinks.createDirectoryLink(copy, outside);
        assertThatThrownBy(program::install).isInstanceOf(PathGuards.LinkException.class);
        assertThat(outside).isEmptyDirectory();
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
