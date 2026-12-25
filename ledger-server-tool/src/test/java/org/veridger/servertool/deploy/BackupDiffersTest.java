// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.FailureException;
import org.veridger.servertool.ServerErrorCode;

/**
 * at the level of the writer, on any file system: a file this command did not render and a backup with other bytes. The writer that
 * {@code prepare-host} uses ({@link DeployFiles#writeIntoHost}) lets the refusal reach the command, which reports every failure
 * of the host with {@link HostFiles#failure}: HOST_FAILED naming both files, never the raw
 * {@code FileAlreadyExistsException}.
 */
@VeridgerKind("UNIT")
class BackupDiffersTest {

    private static final String FOREIGN = "[Unit]\nDescription=hand-written\n";
    private static final String UNIT = "/etc/systemd/system/veridger.service";
    private static final String RENDERED = Text.GENERATED + "\n[Unit]\nDescription=rendered\n";

    @TempDir
    Path tmp;

    private final DeployFiles files = new DeployFiles();
    /** The paths of the unit are Linux paths: the platform that wrote them puts them below the root. */
    private final ServicePlatform linux = DeployTestBeans.platforms().of(DeployLayout.Platform.LINUX);

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6273")
    @Test
    @DisplayName("a file that this command did not render and a backup with other bytes: BackupDiffersException naming both files, nothing of either changed; prepare-host reports it as HOST_FAILED naming both files, not as FileAlreadyExistsException")
    void otherBytesAreRefused() throws IOException {
        Path unit = tmp.resolve("etc/systemd/system/veridger.service");
        Path backup = unit.resolveSibling("veridger.service" + DeployFiles.BACKUP_SUFFIX);
        Files.createDirectories(unit.getParent());
        Files.writeString(unit, FOREIGN + "# changed since\n", StandardCharsets.UTF_8);
        Files.writeString(backup, FOREIGN, StandardCharsets.UTF_8);

        assertThatThrownBy(() -> files.writeIntoHost(linux, tmp, List.of(new RenderedFile(UNIT, RENDERED)), (_, _) -> { }))
                .isInstanceOfSatisfying(DeployFiles.BackupDiffersException.class, refused -> {
                    assertThat(refused.getFile()).isEqualTo(unit.toString());
                    assertThat(refused.getOtherFile()).isEqualTo(backup.toString());
                    FailureException failure = HostFiles.failure(refused);
                    assertThat(failure.code()).isEqualTo(ServerErrorCode.HOST_FAILED);
                    assertThat(failure.arguments().getFirst()).contains(unit.toString()).contains(backup.toString());
                    assertThat(String.join(" ", failure.arguments())).doesNotContain("FileAlreadyExistsException");
                });
        assertThat(Files.readString(unit, StandardCharsets.UTF_8)).isEqualTo(FOREIGN + "# changed since\n");
        assertThat(Files.readString(backup, StandardCharsets.UTF_8)).isEqualTo(FOREIGN);
    }
}
