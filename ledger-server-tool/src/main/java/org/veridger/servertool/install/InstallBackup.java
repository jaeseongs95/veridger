// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.install;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.files.FileKind;
import org.veridger.files.NewFile;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PinnedDirectory.NewFileMode;
import org.veridger.files.PosixAccess;
import org.veridger.servertool.FolderRemoval;
import org.veridger.servertool.deploy.DeployLayout;

/**
 * Captures pre-existing binaries, rendered configuration files, service units, and updater metadata before an
 * installation mutates the host, and restores them (plus removes files created by a failed run) during rollback.
 *
 * <p>Secrets, attachment keys, {@code local.yaml}, and database data are deliberately excluded from snapshots so an
 * upgrade never copies sensitive material into a backup folder.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
final class InstallBackup implements AutoCloseable {

    /** How a file is copied into the backup and back ({@link InstallFiles#copyAtomic(Path, Path, NewFile)} but in a test). */
    @FunctionalInterface
    interface Copier {

        void copy(Path source, Path target, NewFile file) throws IOException;
    }

    private record SavedEntry(Path target, Path snapshot, PosixAccess.@Nullable State posixState) {
    }

    private final Copier copier;
    private final @Nullable Path backupDirectory;
    private final List<SavedEntry> savedEntries;
    private final List<Path> absentBefore;
    @Getter(AccessLevel.PACKAGE)
    private final boolean updaterExistedBefore;

    static InstallBackup capture(InstallPlan plan) throws IOException {
        return capture(plan, InstallFiles::copyAtomic);
    }

    static InstallBackup capture(InstallPlan plan, Copier copier) throws IOException {
        Objects.requireNonNull(plan, "plan");
        List<Path> tracked = trackedPaths(plan);
        Path updaterInstalled = plan.lib().resolve(plan.platformKind().updaterFileName());
        boolean updaterExisted = InstallFiles.isPlainRegularFile(updaterInstalled);

        Path backupDir = null;
        List<SavedEntry> saved = new ArrayList<>();
        List<Path> absent = new ArrayList<>();
        int index = 0;

        try {
            for (Path target : tracked) {
                if (InstallFiles.isPlainRegularFile(target)) {
                    if (backupDir == null) {
                        backupDir = createBackupRoot(plan);
                    }
                    Path snapshot = backupDir.resolve("entry-" + index + ".bak");
                    index++;
                    PosixAccess.State posixState = FileKind.of(target) == FileKind.POSIX
                            ? PosixAccess.read(target)
                            : null;
                    copier.copy(target, snapshot, NewFile.of(NewFileMode.PRIVATE));
                    saved.add(new SavedEntry(target, snapshot, posixState));
                } else {
                    absent.add(target);
                }
            }
            return new InstallBackup(copier, backupDir, saved, absent, updaterExisted);
        } catch (IOException captureFailure) {
            if (backupDir != null) {
                try {
                    FolderRemoval.remove(backupDir);
                } catch (IOException cleanupFailure) {
                    captureFailure.addSuppressed(cleanupFailure);
                }
            }
            throw captureFailure;
        }
    }

    /**
     * Restores all backed-up files and deletes newly created tracked files in reverse order, attaching any restore
     * error as a suppressed exception on {@code primaryFailure} so the original failure is never lost.
     */
    void restore(Throwable primaryFailure) {
        for (Path created : absentBefore.reversed()) {
            try {
                deleteIfPresent(created);
            } catch (IOException failure) {
                primaryFailure.addSuppressed(failure);
            }
        }
        for (SavedEntry entry : savedEntries.reversed()) {
            try {
                PosixAccess.State before = entry.posixState();
                copier.copy(entry.snapshot(), entry.target(),
                        before == null ? NewFile.of(NewFileMode.WORLD_READABLE) : NewFile.like(before));
            } catch (IOException failure) {
                primaryFailure.addSuppressed(failure);
            }
        }
    }

    @Override
    public void close() throws IOException {
        if (backupDirectory != null) {
            FolderRemoval.remove(backupDirectory);
        }
    }

    private static List<Path> trackedPaths(InstallPlan plan) {
        List<Path> paths = new ArrayList<>();
        Path lib = plan.lib();
        // first, so that they are put back last: when the JARs that they were made of are in place again
        for (String program : List.of("mcp", "admin", "server-tool")) {
            paths.add(lib.resolve("run").resolve(program + ".args"));
        }
        paths.add(lib.resolve(DeployLayout.CLI_JAR));
        paths.add(lib.resolve(DeployLayout.SERVER_TOOL_JAR));
        paths.add(lib.resolve(DeployLayout.MCP_JAR));
        paths.add(lib.resolve(DeployLayout.ADMIN_JAR));
        if (plan.platformKind() == InstallPlatform.Kind.WINDOWS) {
            paths.add(lib.resolve(plan.mcpServiceName() + ".exe"));
            paths.add(lib.resolve(plan.adminServiceName() + ".exe"));
            paths.add(lib.resolve(plan.mcpServiceName() + ".xml"));
            paths.add(lib.resolve(plan.adminServiceName() + ".xml"));
            paths.add(lib.resolve(".updater-java"));
        }
        paths.add(lib.resolve(plan.platformKind().updaterFileName()));
        paths.add(lib.resolve(".installed-version"));
        paths.add(lib.resolve(".schema-updates"));

        Path etc = plan.etc();
        paths.add(etc.resolve("application.yaml"));
        paths.add(etc.resolve("mcp.yaml"));
        paths.add(etc.resolve("admin.yaml"));
        paths.add(plan.installedDriverJar());
        paths.add(etc.resolve("driver-state").resolve("jdbc-driver.yaml"));

        Path unitDir = plan.unitDirectory();
        if (unitDir != null) {
            paths.add(unitDir.resolve(plan.mcpServiceName() + ".service"));
            paths.add(unitDir.resolve(plan.adminServiceName() + ".service"));
            paths.add(unitDir.resolve(plan.updaterName() + ".service"));
            paths.add(unitDir.resolve(plan.updaterName() + ".path"));
        }
        return List.copyOf(paths);
    }

    private static Path createBackupRoot(InstallPlan plan) throws IOException {
        Path parent = firstExistingAncestor(plan);
        Path dir = parent.resolve("veridger-install-backup-" + UUID.randomUUID());
        return InstallFiles.createPrivateDirectory(dir);
    }

    private static Path firstExistingAncestor(InstallPlan plan) throws IOException {
        Path root = plan.root();
        if (root != null && Files.isDirectory(root)) {
            return root;
        }
        Path libParent = plan.lib().toAbsolutePath().getParent();
        if (libParent != null && Files.isDirectory(libParent)) {
            return libParent;
        }
        Path etcParent = plan.etc().toAbsolutePath().getParent();
        if (etcParent != null && Files.isDirectory(etcParent)) {
            return etcParent;
        }
        Path jarsDir = plan.jars().toAbsolutePath();
        if (Files.isDirectory(jarsDir)) {
            return jarsDir;
        }
        throw new IOException("No existing parent directory available for installation backup");
    }

    private static void deleteIfPresent(Path target) throws IOException {
        Path absolute = target.toAbsolutePath();
        Path parent = absolute.getParent();
        Path fileNamePath = absolute.getFileName();
        if (parent == null || fileNamePath == null || !Files.isDirectory(parent)) {
            return;
        }
        try (PinnedDirectory pinned = PinnedDirectory.open(parent)) {
            pinned.deleteIfExists(fileNamePath.toString());
        }
    }
}
