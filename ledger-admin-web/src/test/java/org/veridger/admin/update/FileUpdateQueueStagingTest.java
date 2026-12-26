// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.util.unit.DataSize;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.release.SemVer;
import org.veridger.release.UpdateState;
import org.veridger.testing.DirectoryLinks;
import org.veridger.testing.files.FaultFileSystem;
import org.veridger.testing.files.FaultFileSystem.Operation;

/** The files that a staged update puts into the update directory, when something else writes there too. */
@VeridgerKind("UNIT")
class FileUpdateQueueStagingTest {

    private static final String JAR = "ledger-cli.jar";
    private static final String FOREIGN = "of somebody else";
    private static final ReleaseInfo RELEASE = new ReleaseInfo("v4.3.1", new SemVer(4, 3, 1), "", List.of());

    @TempDir
    Path temp;

    private Path updates;
    private Path request;
    private Path jar;

    @BeforeEach
    void makeTheUpdateDirectory() throws IOException {
        updates = Files.createDirectory(temp.resolve("update"));
        request = updates.resolve("request.properties");
        jar = Files.writeString(temp.resolve(JAR), "jar-content");
    }

    private static FileUpdateQueue queue(Path directory) {
        LedgerAdminProperties properties = new LedgerAdminProperties("admin-token-0123456789", "agent-token-0123456789",
                List.of("localhost"), DataSize.ofKilobytes(64), directory.resolve("jdbc-driver.yaml"),
                directory.resolve("drivers"),
                new LedgerAdminProperties.Lockout(Duration.ofSeconds(60), 50, Duration.ofSeconds(1)),
                new LedgerAdminProperties.Oidc(null, null),
                new LedgerAdminProperties.Mcp(null, Duration.ofSeconds(2)), SignInMethod.TOKEN,
                new LedgerAdminProperties.Passkey(null, List.of(), "Ledger admin"),
                new LedgerAdminProperties.Update(true, "jaeseongs95/veridger", "https://api.github.com",
                        List.of("api.github.com"), directory, Duration.ofSeconds(5), "4.3.0", null));
        return new FileUpdateQueue(properties);
    }

    private static void stage(Path directory, Path source) throws IOException {
        queue(directory).stageAndRequest(RELEASE, Map.of(JAR, source), Map.of(JAR, "a".repeat(64)),
                "# veridger-release v4.3.1\n", "owner", Instant.parse("2026-11-27T00:00:00Z"));
    }

    private void assertStaged() {
        assertThat(updates.resolve("staged").resolve(JAR)).hasContent("jar-content");
        assertThat(updates.resolve("staged/SHA256SUMS")).hasContent("# veridger-release v4.3.1\n");
        assertThat(request).content().contains("targetVersion=4.3.1").contains("sha256." + JAR + "=" + "a".repeat(64));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7469")
    @Test
    @DisplayName("a second name of another file, where a temporary file could be expected, is not written through")
    void anotherFileIsNotWrittenThrough() throws IOException {
        Path foreign = Files.writeString(temp.resolve("foreign"), FOREIGN);
        Files.createDirectory(updates.resolve("staged"));
        Files.createLink(updates.resolve("staged/SHA256SUMS.tmp"), foreign);
        Files.createLink(updates.resolve("request.properties.tmp"), foreign);

        stage(updates, jar);

        assertThat(foreign).hasContent(FOREIGN);
        assertStaged();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7470")
    @Test
    @DisplayName("an update directory whose path steps back over a directory link is refused: its state is unknown, and nothing is staged")
    void aStepBackOverALinkIsRefused() throws IOException {
        Path outside = Files.createDirectories(temp.resolve("outside").resolve("deep"));
        Path link = temp.resolve("link");
        DirectoryLinks.createDirectoryLink(link, outside);
        Path steppingBack = link.resolve("..").resolve("update");

        assertThat(queue(steppingBack).readStatus().state()).isEqualTo(UpdateState.UNKNOWN);
        assertThatThrownBy(() -> stage(steppingBack, jar)).isInstanceOf(IOException.class).hasMessageContaining("ancestor");

        assertThat(updates).isEmptyDirectory();
        assertThat(outside.resolveSibling("update")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7471")
    @Test
    @DisplayName("a file that takes the path of a staged file right before it is moved is not staged")
    void anotherFileIsNotStaged() {
        FaultFileSystem swapping = new FaultFileSystem(FileSystems.getDefault()).swapsBeforeMove(FOREIGN);

        Throwable refused = catchThrowable(() -> stage(swapping.wrap(updates), jar));

        if (refused == null) {
            assertStaged();
        } else {
            // a host that cannot keep the other file out sees it, and requests nothing
            assertThat(refused).hasStackTraceContaining("changed while it was written");
            assertThat(request).doesNotExist();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7472")
    @Test
    @DisplayName("a request that appears while the jars are staged is kept, and the second one fails")
    void aRequestMadeMeanwhileIsKept() {
        FaultFileSystem racing = new FaultFileSystem(FileSystems.getDefault()).failing(Operation.READ, _ -> {
            try {
                Files.writeString(request, FOREIGN);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
            return false;
        });

        assertThatThrownBy(() -> stage(updates, racing.wrap(jar))).isInstanceOf(FileAlreadyExistsException.class);

        assertThat(request).hasContent(FOREIGN);
    }
}
