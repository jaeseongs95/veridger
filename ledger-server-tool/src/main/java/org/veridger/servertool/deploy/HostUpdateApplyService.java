// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.util.backoff.BackOff;
import org.veridger.attestation.Sha256Hex;
import org.veridger.commandline.CliOutput;
import org.veridger.files.FileModes;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PinnedDirectory.NewFileMode;
import org.veridger.files.PrivateFolder;
import org.veridger.files.PrivateTemp;
import org.veridger.release.ChecksumVerifier;
import org.veridger.release.ReleaseDownloader;
import org.veridger.release.SemVer;
import org.veridger.release.UpdateState;
import org.veridger.servertool.FolderRemoval;
import org.veridger.servertool.Utf8Text;

/**
 * Orchestrates the privileged host update flow ({@code host-update apply}) uniformly on Linux and Windows using pinned
 * directory handles ({@link PinnedDirectory}), HTTPS-only release manifest verification ({@link ReleaseDownloader} and
 * {@link ChecksumVerifier}), schema preflight/backup/migration ({@link HostUpdateDatabaseOperations}), service control
 * ({@link HostUpdateServiceControl}), loopback health polling ({@link HostUpdateHealthProbe}), and rollback or
 * {@code RECOVERY_REQUIRED} handling.
 *
 * <p>Never trusts a {@code SHA256SUMS} file inside the service-writable update directory, enforces a monotonic version
 * floor against {@code <lib>/.installed-version} (or installed JAR manifests), and verifies the Ed25519 SSH signature and
 * release binding line before reading any digest. Staged JARs are copied into a private work directory before their digests
 * are checked or the installation directory is touched. The updater script, which the installer puts there too, is no part of the
 * request: it is downloaded from the same release and checked with the same signed list.
 */
public final class HostUpdateApplyService {

    static final String UPDATE_DIR_NAME = "update";
    static final String STAGED_DIR_NAME = "staged";
    static final String REQUEST_FILE_NAME = "request.properties";
    static final String STATUS_FILE_NAME = "status.properties";
    static final String SUMS_FILE_NAME = "SHA256SUMS";
    static final String SUMS_SIG_FILE_NAME = "SHA256SUMS.sig";
    static final String LOCK_FILE_NAME = ".host-update.lock";
    static final String INSTALLED_VERSION_FILE = ".installed-version";
    static final String RECOVERY_MARKER_FILE = ".schema-update-in-progress";

    private static final long MAX_VERSION_FILE_BYTES = 4096L;
    private static final int MAX_PREFLIGHT_DETAIL_CHARS = 200;
    /** The updater scripts, of which an installation has the one of its platform, or none. */
    private static final List<String> UPDATER_SCRIPTS = List.of(DeployLayout.UPDATER_SH, DeployLayout.UPDATER_CMD);
    /** What an update changes in the installation folder, and a rollback puts back. */
    private static final List<String> INSTALLED_FILES = Stream.of(HostUpdateApplyOptions.SERVER_JARS, UPDATER_SCRIPTS,
            List.of(INSTALLED_VERSION_FILE)).flatMap(List::stream).toList();
    /** What an installation can lack: the updater of 18.0.0 installs no server tool, and one that was never updated has no version. */
    private static final Set<String> OPTIONAL_FILES = Set.of(DeployLayout.SERVER_TOOL_JAR, DeployLayout.UPDATER_SH,
            DeployLayout.UPDATER_CMD, INSTALLED_VERSION_FILE);
    private static final DateTimeFormatter BACKUP_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
            .withZone(ZoneOffset.UTC);

    /** Injectable creator for private backup directories inside {@code lib}. */
    @FunctionalInterface
    interface PrivateDirectoryCreator {
        void create(Path directory) throws IOException;
    }

    /** The one-time move of the key folder of the attachments ({@link AttachmentKeyRelocation#relocateOnUpdate}). */
    @FunctionalInterface
    interface KeyRelocation {
        Optional<AttachmentKeyRelocation.Moved> relocate(String name, Path etc) throws IOException;
    }

    private final ReleaseDownloader downloader;
    private final ChecksumVerifier checksumVerifier;
    private final HostUpdateDatabaseOperations databaseOperations;
    private final HostUpdateServiceControl serviceControl;
    private final HostUpdateHealthProbe healthProbe;
    private final Clock clock;
    private final Function<Duration, BackOff> healthWaits;
    private final PrivateDirectoryCreator privateDirectoryCreator;
    private final KeyRelocation keyRelocation;
    private final HostCommands commands;
    private final CliOutput output;

    HostUpdateApplyService(
            ReleaseDownloader downloader,
            ChecksumVerifier checksumVerifier,
            HostUpdateDatabaseOperations databaseOperations,
            HostUpdateServiceControl serviceControl,
            HostUpdateHealthProbe healthProbe,
            Clock clock,
            Function<Duration, BackOff> healthWaits,
            PrivateDirectoryCreator privateDirectoryCreator,
            KeyRelocation keyRelocation,
            HostCommands commands,
            CliOutput output) {
        this.downloader = Objects.requireNonNull(downloader, "downloader");
        this.checksumVerifier = Objects.requireNonNull(checksumVerifier, "checksumVerifier");
        this.databaseOperations = Objects.requireNonNull(databaseOperations, "databaseOperations");
        this.serviceControl = Objects.requireNonNull(serviceControl, "serviceControl");
        this.healthProbe = Objects.requireNonNull(healthProbe, "healthProbe");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.healthWaits = Objects.requireNonNull(healthWaits, "healthWaits");
        this.privateDirectoryCreator = Objects.requireNonNull(privateDirectoryCreator, "privateDirectoryCreator");
        this.keyRelocation = Objects.requireNonNull(keyRelocation, "keyRelocation");
        this.commands = Objects.requireNonNull(commands, "commands");
        this.output = Objects.requireNonNull(output, "output");
    }

    /** Executes one host update cycle against {@code options}. */
    public HostUpdateApplyResult apply(HostUpdateApplyOptions options) {
        Objects.requireNonNull(options, "options");
        Path lib;
        Path etc;
        try {
            // Walk paths as supplied before normalizing, so a link followed by a parent reference is still checked.
            PathGuards.requirePlainDirectories(options.lib(), true);
            PathGuards.requirePlainDirectories(options.etc(), true);
            Path javaPath = options.javaExecutable();
            if (javaPath != null) {
                verifyPlainJavaExecutable(javaPath);
            }
            lib = options.lib().toAbsolutePath().normalize();
            etc = options.etc().toAbsolutePath().normalize();
        } catch (IOException | IllegalArgumentException refused) {
            return HostUpdateApplyResult.failed("", "Refused unsafe host path: " + describe(refused));
        }

        PinnedDirectory etcPin = null;
        PinnedDirectory libPin = null;
        PinnedDirectory updPin = null;
        try {
            try {
                etcPin = PinnedDirectory.open(etc);
                libPin = PinnedDirectory.open(lib);
                if (!etcPin.listNames().contains(UPDATE_DIR_NAME)) {
                    return HostUpdateApplyResult.noRequest();
                }
                updPin = etcPin.openDirectory(UPDATE_DIR_NAME);
                if (!updPin.listNames().contains(REQUEST_FILE_NAME)) {
                    return HostUpdateApplyResult.noRequest();
                }
            } catch (IOException failure) {
                return HostUpdateApplyResult.failed("", "Failed to pin update directories: " + describe(failure));
            }
            return applyLocked(options, lib, etc, libPin, updPin);
        } finally {
            closeQuietly(updPin, UPDATE_DIR_NAME);
            closeQuietly(libPin, "lib");
            closeQuietly(etcPin, "etc");
        }
    }

    private HostUpdateApplyResult applyLocked(HostUpdateApplyOptions options, Path lib, Path etc,
            PinnedDirectory libPin, PinnedDirectory updPin) {
        Path lockPath = lib.resolve(LOCK_FILE_NAME);
        try {
            Optional<BasicFileAttributes> lockAttrs = PathGuards.readPlainIfPresent(lockPath);
            if (lockAttrs.isPresent() && !lockAttrs.orElseThrow().isRegularFile()) {
                return failAndCleanup(updPin, "", "Refused non-regular updater lock file");
            }
        } catch (IOException refused) {
            return failAndCleanup(updPin, "", "Refused unsafe updater lock file");
        }

        FileChannel lockChannel;
        try {
            lockChannel = FileChannel.open(
                    lockPath,
                    Set.of(StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                    FileModes.creation(lib, FileModes.PRIVATE));
        } catch (IOException lockFailure) {
            return failAndCleanup(updPin, "", "Failed to acquire updater lock: " + describe(lockFailure));
        }

        FileLock lock = null;
        try {
            lock = tryAcquireLock(lockChannel);
            if (lock == null) {
                return HostUpdateApplyResult.alreadyLocked();
            }
            return runWithLock(options, lib, etc, libPin, updPin);
        } catch (IOException lockFailure) {
            return failAndCleanup(updPin, "", "Failed to acquire updater lock: " + describe(lockFailure));
        } finally {
            releaseLockQuietly(lock);
            closeChannelQuietly(lockChannel);
        }
    }

    private HostUpdateApplyResult runWithLock(HostUpdateApplyOptions options, Path lib, Path etc,
            PinnedDirectory libPin, PinnedDirectory updPin) {
        Path workDir;
        try {
            workDir = PrivateTemp.directory(lib, ".veridger-upd-");
        } catch (IOException failure) {
            return failAndCleanup(updPin, "", "Failed to create private work directory: " + describe(failure));
        }
        try {
            return runInWorkDir(options, lib, etc, libPin, updPin, workDir);
        } finally {
            deleteWorkDir(workDir, lib);
        }
    }

    private HostUpdateApplyResult runInWorkDir(HostUpdateApplyOptions options, Path lib, Path etc,
            PinnedDirectory libPin, PinnedDirectory updPin, Path workDir) {
        // Re-check under the lock so a concurrent invocation that consumed the request exits cleanly.
        try {
            if (!updPin.listNames().contains(REQUEST_FILE_NAME)) {
                return HostUpdateApplyResult.noRequest();
            }
        } catch (IOException failure) {
            return failAndCleanup(updPin, "", "Failed to inspect update directory: " + describe(failure));
        }

        HostUpdateRequest request;
        try {
            byte[] requestBytes = updPin.readAllBytes(REQUEST_FILE_NAME, HostUpdateApplyOptions.MAX_REQUEST_BYTES);
            request = HostUpdateRequest.parse(requestBytes);
        } catch (IOException | IllegalArgumentException failure) {
            return failAndCleanup(updPin, "", "Refused unsafe or invalid request.properties: " + describe(failure));
        }

        String targetVersion = request.targetVersion().text();
        String expectedTag = request.tagName();

        HostUpdateApplyResult existingRecovery = checkRecoveryMarker(lib, libPin, updPin, targetVersion);
        if (existingRecovery != null) {
            return existingRecovery;
        }

        try {
            Optional<SemVer> installed = readInstalledVersion(lib, libPin);
            if (installed.isPresent() && !request.targetVersion().isNewerThan(installed.orElseThrow())) {
                return failAndCleanup(updPin, targetVersion,
                        "targetVersion " + targetVersion + " must be newer than installed version "
                                + installed.orElseThrow().text());
            }
        } catch (IOException | IllegalArgumentException unreadable) {
            return failAndCleanup(updPin, targetVersion, "The installed version could not be read");
        }

        Map<String, String> manifestDigests;
        try {
            manifestDigests = fetchAndVerifyManifest(options.repository(), expectedTag);
        } catch (IOException | IllegalArgumentException failure) {
            return failAndCleanup(updPin, targetVersion, describe(failure));
        }

        PinnedDirectory stagedPin;
        try {
            stagedPin = updPin.openDirectory(STAGED_DIR_NAME);
        } catch (IOException stagedFailure) {
            return failAndCleanup(updPin, targetVersion,
                    "Missing or unsafe staged directory: " + describe(stagedFailure));
        }
        try {
            try {
                stageAndVerifyJars(stagedPin, libPin, workDir, request, manifestDigests);
                stageAndVerifyScripts(options.repository(), expectedTag, libPin, workDir, manifestDigests);
            } catch (IOException | IllegalArgumentException failure) {
                return failAndCleanup(updPin, targetVersion, describe(failure));
            }

            HostUpdateDatabaseOperations.Plan plan;
            try {
                plan = databaseOperations.plan(lib, workDir, etc);
            } catch (IOException | RuntimeException failure) {
                return failAndCleanup(updPin, targetVersion, formatPreflightFailure(failure));
            }

            Path backupDir = lib.resolve("backup-" + BACKUP_STAMP.format(clock.instant()) + "." + shortId());
            CheckedFiles previous;
            try {
                privateDirectoryCreator.create(backupDir);
                previous = backupInstalledFiles(libPin, backupDir);
            } catch (IOException failure) {
                return failAndCleanup(updPin, targetVersion, "Failed to back up the installed files: " + describe(failure));
            }

            return executeSwapAndVerify(options, lib, etc, libPin, updPin, stagedPin, new CheckedFiles(workDir, manifestDigests),
                    previous, targetVersion, plan);
        } finally {
            releaseServicesSafe();
            closeQuietly(stagedPin, STAGED_DIR_NAME);
        }
    }

    private @Nullable HostUpdateApplyResult checkRecoveryMarker(Path lib, PinnedDirectory libPin,
            PinnedDirectory updPin, String targetVersion) {
        try {
            if (libPin.listNames().contains(RECOVERY_MARKER_FILE)) {
                Path recovery = lib.resolve(RECOVERY_MARKER_FILE);
                String message = "Resolve the previous schema update using " + recovery + " before retrying";
                writeStatusSafe(updPin, UpdateState.RECOVERY_REQUIRED, targetVersion, message);
                removeRequestSafe(updPin);
                return HostUpdateApplyResult.recoveryRequired(targetVersion, message);
            }
            return null;
        } catch (IOException failure) {
            return failAndCleanup(updPin, targetVersion,
                    "Could not inspect schema recovery marker: " + describe(failure));
        }
    }

    private static URI releaseFile(String repository, String tag, String file) {
        return URI.create("https://github.com/" + repository + "/releases/download/" + tag + "/" + file);
    }

    private Map<String, String> fetchAndVerifyManifest(String repository, String expectedTag) throws IOException {
        URI sumsUri = releaseFile(repository, expectedTag, SUMS_FILE_NAME);
        URI sigUri = releaseFile(repository, expectedTag, SUMS_SIG_FILE_NAME);
        byte[] sumsBytes = downloader.downloadBytes(sumsUri, HostUpdateApplyOptions.MAX_MANIFEST_BYTES);
        byte[] sigBytes;
        try {
            sigBytes = downloader.downloadBytes(sigUri, HostUpdateApplyOptions.MAX_SIGNATURE_BYTES);
        } catch (IOException downloadFailure) {
            throw new IOException("The release is not signed: failed to fetch " + SUMS_SIG_FILE_NAME + " over HTTPS",
                    downloadFailure);
        }
        // Verify signature before decoding or parsing any content from SHA256SUMS.
        checksumVerifier.verifyManifestSignature(sumsBytes, sigBytes);
        String sumsText = Utf8Text.decode(sumsBytes, SUMS_FILE_NAME);
        checksumVerifier.verifyManifestRelease(sumsText, expectedTag);
        return checksumVerifier.parseManifest(sumsText);
    }

    /** The files in a private folder directly below {@code lib}, and the digest of each when it was put there. */
    private record CheckedFiles(Path folder, Map<String, String> digests) {

        PinnedDirectory open(PinnedDirectory libPin) throws IOException {
            return openBelow(libPin, folder);
        }
    }

    private static PinnedDirectory openBelow(PinnedDirectory libPin, Path folder) throws IOException {
        return libPin.openDirectory(String.valueOf(folder.getFileName()));
    }

    private void stageAndVerifyJars(PinnedDirectory stagedPin, PinnedDirectory libPin, Path workDir,
            HostUpdateRequest request, Map<String, String> manifestDigests) throws IOException {
        try (PinnedDirectory workPin = openBelow(libPin, workDir)) {
            for (String jar : HostUpdateApplyOptions.SERVER_JARS) {
                String manifestHash = manifestDigest(manifestDigests, jar);
                String requestHash = request.sha256ByJar().get(jar);
                if (requestHash == null) {
                    throw new IOException("request.properties missing sha256 entry for " + jar);
                }
                workPin.writeAtomic(jar, NewFileMode.PRIVATE, out -> {
                    DigestedCopy copy = new DigestedCopy(out);
                    try {
                        copy.copy(stagedPin, jar);
                    } catch (FileSystemException missingOrUnsafe) {
                        copy.rethrowWriteFailure();
                        throw new IOException("Missing or unsafe staged jar: " + jar, missingOrUnsafe);
                    }
                    String digest = copy.digest();
                    checksumVerifier.verifyDigest(jar, digest, manifestHash);
                    checksumVerifier.verifyDigest(jar, digest, requestHash);
                });
            }
        }
    }

    /** Downloads the updater script that this installation has; one that it lacks is the business of the installer. */
    private void stageAndVerifyScripts(String repository, String tag, PinnedDirectory libPin, Path workDir,
            Map<String, String> manifestDigests) throws IOException {
        try (PinnedDirectory workPin = openBelow(libPin, workDir)) {
            for (String script : installedScripts(libPin)) {
                String manifestHash = manifestDigest(manifestDigests, script);
                byte[] content = downloader.downloadBytes(releaseFile(repository, tag, script),
                        HostUpdateApplyOptions.MAX_SCRIPT_BYTES);
                checksumVerifier.verifyDigest(script, Sha256Hex.of(content), manifestHash);
                workPin.writeAtomic(script, NewFileMode.PRIVATE, out -> out.write(content));
            }
        }
    }

    private static List<String> installedScripts(PinnedDirectory libPin) throws IOException {
        List<String> installed = libPin.listNames();
        return UPDATER_SCRIPTS.stream().filter(installed::contains).toList();
    }

    private static String manifestDigest(Map<String, String> manifestDigests, String file) throws IOException {
        String digest = manifestDigests.get(file);
        if (digest == null) {
            throw new IOException("SHA256SUMS missing entry for " + file);
        }
        return digest;
    }

    private HostUpdateApplyResult executeSwapAndVerify(
            HostUpdateApplyOptions options,
            Path lib,
            Path etc,
            PinnedDirectory libPin,
            PinnedDirectory updPin,
            PinnedDirectory stagedPin,
            CheckedFiles candidates,
            CheckedFiles previous,
            String targetVersion,
            HostUpdateDatabaseOperations.Plan plan) {
        Path backupDir = previous.folder();
        String mcpService = options.mcpServiceName();
        String adminService = options.adminServiceName();
        boolean servicesStopped = false;
        boolean replacing = false;
        boolean schemaStarted = false;
        boolean recoveryWritten = false;
        AttachmentKeyRelocation.@Nullable Moved keys = null;
        Map<Path, byte[]> startArguments = new HashMap<>();
        try {
            // set first: one of the two may be down when the other cannot be stopped
            servicesStopped = true;
            serviceControl.stopServices(mcpService, adminService);
            keys = keyRelocation.relocate(options.name(), etc).orElse(null);
            if (keys != null) {
                output.info("Moved the attachment keys from " + keys.from() + " to " + keys.to());
            }

            if (plan == HostUpdateDatabaseOperations.Plan.MIGRATE) {
                try {
                    databaseOperations.backup(lib, backupDir);
                } catch (IOException | IllegalArgumentException backupFailure) {
                    throw new IOException("Database backup failed; see " + backupDir.resolve("backup.log"),
                            backupFailure);
                }
                String markerText = "target=" + targetVersion + "\nbackup=" + backupDir + "\n";
                libPin.writeAtomic(RECOVERY_MARKER_FILE, markerText.getBytes(StandardCharsets.UTF_8));
                recoveryWritten = true;
            }

            replacing = true;
            startArguments.putAll(AotStart.reset(lib));
            try (PinnedDirectory workPin = candidates.open(libPin)) {
                for (String jar : HostUpdateApplyOptions.SERVER_JARS) {
                    installChecked(workPin, libPin, jar, candidates.digests().get(jar));
                }
                for (String script : installedScripts(workPin)) {
                    installChecked(workPin, libPin, script, candidates.digests().get(script));
                }
            }

            if (plan == HostUpdateDatabaseOperations.Plan.MIGRATE) {
                schemaStarted = true;
                try {
                    databaseOperations.migrate(lib, lib, backupDir);
                } catch (IOException | IllegalArgumentException migrationFailure) {
                    throw new IOException("Database migration failed", migrationFailure);
                }
            }

            serviceControl.startServices(mcpService, adminService);
            servicesStopped = false;

            waitForBothHealthy(options, mcpService, adminService);

            writeInstalledVersion(libPin, targetVersion);
            if (recoveryWritten) {
                libPin.deleteIfExists(RECOVERY_MARKER_FILE);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return handleFailure(options, libPin, updPin, previous, targetVersion, "Host update was interrupted", keys, startArguments,
                    servicesStopped, replacing, schemaStarted, recoveryWritten);
        } catch (IOException | RuntimeException failure) {
            return handleFailure(options, libPin, updPin, previous, targetVersion, describe(failure), keys, startArguments,
                    servicesStopped, replacing, schemaStarted, recoveryWritten);
        }

        String successDetail = successDetail(mcpService, adminService);
        finalizeQueueSuccess(updPin, stagedPin, targetVersion, successDetail);
        // the update has succeeded and says so: what follows only makes later starts faster
        makeAotCaches(options, lib, etc);
        return HostUpdateApplyResult.succeeded(targetVersion, successDetail);
    }

    /** Tells of each service whether its health was checked: one that the operator had disabled was not started. */
    private String successDetail(String mcpService, String adminService) {
        List<String> off = Stream.of(mcpService, adminService).filter(serviceControl::keptOff).toList();
        if (off.isEmpty()) {
            return "Updated and verified both /healthz endpoints";
        }
        String left = "left disabled and did not check " + String.join(" and ", off);
        return Stream.of(mcpService, adminService).filter(service -> !off.contains(service)).findFirst()
                .map(checked -> "Updated, verified /healthz of " + checked + ", and " + left)
                .orElse("Updated, and " + left);
    }

    private HostUpdateApplyResult handleFailure(
            HostUpdateApplyOptions options,
            PinnedDirectory libPin,
            PinnedDirectory updPin,
            CheckedFiles previous,
            String targetVersion,
            String reason,
            AttachmentKeyRelocation.@Nullable Moved keys,
            Map<Path, byte[]> startArguments,
            boolean servicesStopped,
            boolean replacing,
            boolean schemaStarted,
            boolean recoveryWritten) {
        Path backupDir = previous.folder();
        String mcpService = options.mcpServiceName();
        String adminService = options.adminServiceName();

        if (schemaStarted) {
            stopBestEffort(mcpService, adminService);
            String detail = reason + "; database backup and logs: " + backupDir;
            writeStatusSafe(updPin, UpdateState.RECOVERY_REQUIRED, targetVersion, detail);
            removeRequestSafe(updPin);
            return HostUpdateApplyResult.recoveryRequired(targetVersion, detail);
        }

        if (replacing) {
            stopBestEffort(mcpService, adminService);
            putKeysBack(keys);
            resetStartArguments(options);
            String restoreProblem = restoreInstalledFiles(libPin, previous);
            if (restoreProblem != null) {
                String detail = reason + "; rollback failed (" + restoreProblem + "); backup: " + backupDir;
                writeStatusSafe(updPin, UpdateState.RECOVERY_REQUIRED, targetVersion, detail);
                removeRequestSafe(updPin);
                return HostUpdateApplyResult.recoveryRequired(targetVersion, detail);
            }
            try {
                // the folders that they name were not touched
                AotStart.restore(startArguments);
                serviceControl.startServices(mcpService, adminService);
                waitForBothHealthy(options, mcpService, adminService);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                String detail = reason + "; interrupted while verifying rolled-back services; backup: " + backupDir;
                writeStatusSafe(updPin, UpdateState.RECOVERY_REQUIRED, targetVersion, detail);
                removeRequestSafe(updPin);
                return HostUpdateApplyResult.recoveryRequired(targetVersion, detail);
            } catch (IOException | RuntimeException recoveryFailure) {
                String detail = reason + "; rolled-back services failed to recover (" + describe(recoveryFailure)
                        + "); backup: " + backupDir;
                writeStatusSafe(updPin, UpdateState.RECOVERY_REQUIRED, targetVersion, detail);
                removeRequestSafe(updPin);
                return HostUpdateApplyResult.recoveryRequired(targetVersion, detail);
            }
            if (recoveryWritten) {
                deleteRecoveryMarkerSafe(libPin);
            }
            writeStatusSafe(updPin, UpdateState.ROLLED_BACK, targetVersion, reason);
            removeRequestSafe(updPin);
            return HostUpdateApplyResult.rolledBack(targetVersion, reason);
        }

        putKeysBack(keys);
        if (servicesStopped) {
            startBestEffort(mcpService, adminService);
        }
        if (recoveryWritten) {
            deleteRecoveryMarkerSafe(libPin);
        }
        writeStatusSafe(updPin, UpdateState.FAILED, targetVersion, reason);
        removeRequestSafe(updPin);
        return HostUpdateApplyResult.failed(targetVersion, reason);
    }

    private void makeAotCaches(HostUpdateApplyOptions options, Path lib, Path etc) {
        Path pinned = options.javaExecutable();
        String java = pinned != null ? pinned.toString() : ProcessHandle.current().info().command().orElse("java");
        try {
            List<String> account = serviceControl.serviceAccountCommand(options.mcpServiceName());
            List<String> missing = account == null
                    ? AotStart.build(commands, lib, etc, java, databaseOperations.trainingDriver(lib))
                    : AotStart.buildAs(commands, lib, etc, java, account);
            if (!missing.isEmpty()) {
                output.warn("No AOT cache for " + String.join(", ", missing) + ": the training start did not succeed, or the host "
                        + "keeps no driver, settings and secrets for it that only an administrator can change. It runs as the "
                        + "account of the updater. The new JARs start without a cache, more slowly. Run the installer of this "
                        + "release to make the caches.");
            }
            AotStart.removeUnused(lib);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            output.warn("Interrupted while making the AOT caches.");
        } catch (IOException | RuntimeException failure) {
            output.warn("The AOT caches were not completed: " + describe(failure));
        }
    }

    private void resetStartArguments(HostUpdateApplyOptions options) {
        try {
            AotStart.reset(options.lib().toAbsolutePath().normalize());
        } catch (IOException failure) {
            output.warn("Could not point the start arguments at the installed JARs: " + describe(failure));
        }
    }

    /** A failed update that changed no schema leaves the installation as it was, the key folder included. */
    private void putKeysBack(AttachmentKeyRelocation.@Nullable Moved moved) {
        if (moved == null) {
            return;
        }
        try {
            moved.undo();
        } catch (IOException failure) {
            output.warn("Could not move the attachment keys back to " + moved.from() + "; they are in " + moved.to() + ": "
                    + describe(failure));
        }
    }

    /** Waits for the two services, which start at the same time, no longer than the ceiling for both together. */
    private void waitForBothHealthy(HostUpdateApplyOptions options, String mcpService, String adminService)
            throws IOException, InterruptedException {
        HealthPolling polling = new HealthPolling(healthWaits, clock, options.healthCeiling());
        waitForHealth(polling, mcpService, options.mcpPort(), "MCP", options.healthCeiling());
        waitForHealth(polling, adminService, options.adminPort(), "Admin", options.healthCeiling());
    }

    private void waitForHealth(HealthPolling polling, String serviceName, int port, String label, Duration ceiling)
            throws IOException, InterruptedException {
        if (serviceControl.keptOff(serviceName)) {
            return;
        }
        long restartsAtStart = queryStateOrUnknown(serviceName).restartCount();
        polling.await(() -> {
            if (healthProbe.probe(port).up()) {
                return Optional.empty();
            }
            requireStillStarting(serviceName, label, restartsAtStart);
            return Optional.of(new IOException(label + " service " + serviceName
                    + " is still running but /healthz did not return UP within the "
                    + ceiling.toSeconds() + "s safety ceiling"));
        });
    }

    /** A service that has stopped or crashed is not waited for. */
    private void requireStillStarting(String serviceName, String label, long restartsAtStart)
            throws IOException, InterruptedException {
        HostUpdateServiceControl.ServiceState state = queryStateOrUnknown(serviceName);
        if (state.phase() == HostUpdateServiceControl.Phase.AUTO_RESTART) {
            throw new IOException(label + " service " + serviceName
                    + " crashed and waits for its restart (" + state.subState()
                    + "); /healthz did not return UP");
        }
        if (state.phase() != HostUpdateServiceControl.Phase.ACTIVE
                && state.phase() != HostUpdateServiceControl.Phase.ACTIVATING) {
            throw new IOException(label + " service " + serviceName + " is "
                    + state.activeState() + " (" + state.subState()
                    + "); /healthz did not return UP");
        }
        if (state.restartCount() > restartsAtStart) {
            throw new IOException(label + " service " + serviceName
                    + " was restarted after a crash (" + restartsAtStart + " to " + state.restartCount()
                    + " restarts); /healthz did not return UP");
        }
    }

    private HostUpdateServiceControl.ServiceState queryStateOrUnknown(String serviceName) throws InterruptedException {
        try {
            return serviceControl.queryState(serviceName);
        } catch (IOException queryFailure) {
            output.warn("Could not query service state for " + serviceName + ": " + describe(queryFailure));
            return HostUpdateServiceControl.ServiceState.unknown();
        }
    }

    private Optional<SemVer> readInstalledVersion(Path lib, PinnedDirectory libPin) throws IOException {
        List<String> entries = libPin.listNames();
        if (entries.contains(INSTALLED_VERSION_FILE)) {
            byte[] bytes = libPin.readAllBytes(INSTALLED_VERSION_FILE, MAX_VERSION_FILE_BYTES);
            String raw = Utf8Text.decode(bytes, INSTALLED_VERSION_FILE).strip();
            Optional<SemVer> version = JarVersion.parse(raw);
            if (version.isEmpty()) {
                throw new IOException(INSTALLED_VERSION_FILE + " names no version X.Y.Z");
            }
            return version;
        }
        for (String jar : List.of(DeployLayout.ADMIN_JAR, DeployLayout.CLI_JAR)) {
            if (!entries.contains(jar)) {
                continue;
            }
            if (!libPin.isRegularFile(jar)) {
                throw new IOException("Refused non-regular installed jar: " + jar);
            }
            libPin.verifyUnchanged();
            Optional<SemVer> fromManifest = JarVersion.read(lib.resolve(jar));
            if (fromManifest.isPresent()) {
                return fromManifest;
            }
        }
        return Optional.empty();
    }

    private static CheckedFiles backupInstalledFiles(PinnedDirectory libPin, Path backupDir) throws IOException {
        Map<String, String> digests = new HashMap<>();
        List<String> installed = libPin.listNames();
        try (PinnedDirectory backupPin = openBelow(libPin, backupDir)) {
            for (String file : INSTALLED_FILES) {
                if (OPTIONAL_FILES.contains(file) && !installed.contains(file)) {
                    continue;
                }
                backupPin.writeAtomic(file, NewFileMode.PRIVATE, out -> {
                    DigestedCopy copy = new DigestedCopy(out);
                    copy.copy(libPin, file);
                    digests.put(file, copy.digest());
                });
            }
        }
        return new CheckedFiles(backupDir, Map.copyOf(digests));
    }

    private @Nullable String restoreInstalledFiles(PinnedDirectory libPin, CheckedFiles previous) {
        String firstProblem = null;
        try (PinnedDirectory backupPin = previous.open(libPin)) {
            for (String file : INSTALLED_FILES) {
                try {
                    if (previous.digests().containsKey(file)) {
                        installChecked(backupPin, libPin, file, previous.digests().get(file));
                    } else {
                        libPin.deleteIfExists(file);
                    }
                } catch (IOException failure) {
                    if (firstProblem == null) {
                        firstProblem = file + ": " + describe(failure);
                    }
                    output.warn("Rollback failed to restore " + file + ": " + describe(failure));
                }
            }
        } catch (IOException failure) {
            output.warn("Rollback failed to use the backup folder: " + describe(failure));
            return firstProblem == null ? describe(failure) : firstProblem;
        }
        return firstProblem;
    }

    /**
     * Replaces an installed file by the one in the private folder {@code from}, in pieces. The digest is computed of the bytes that
     * are written into the new file, which takes the name of the installed one only if it is the digest of the check before.
     */
    private void installChecked(PinnedDirectory from, PinnedDirectory libPin, String file, @Nullable String sha256)
            throws IOException {
        // the modes that the installer gives them: systemd runs the script itself
        NewFileMode mode = DeployLayout.UPDATER_SH.equals(file) ? NewFileMode.WORLD_EXECUTABLE : NewFileMode.WORLD_READABLE;
        libPin.writeAtomic(file, mode, out -> {
            DigestedCopy copy = new DigestedCopy(out);
            copy.copy(from, file);
            checksumVerifier.verifyDigest(file, copy.digest(), sha256);
        });
    }

    private static void writeInstalledVersion(PinnedDirectory libPin, String targetVersion) throws IOException {
        byte[] content = (targetVersion + "\n").getBytes(StandardCharsets.UTF_8);
        libPin.writeAtomic(INSTALLED_VERSION_FILE, NewFileMode.WORLD_READABLE, out -> out.write(content));
    }

    private void finalizeQueueSuccess(PinnedDirectory updPin, PinnedDirectory stagedPin, String targetVersion,
            String detail) {
        try {
            writeStatus(updPin, UpdateState.SUCCEEDED, targetVersion, detail);
            for (String jar : HostUpdateApplyOptions.SERVER_JARS) {
                deleteEntrySafe(stagedPin, jar);
            }
            deleteEntrySafe(stagedPin, SUMS_FILE_NAME);
            updPin.deleteIfExists(REQUEST_FILE_NAME);
        } catch (IOException finalizeFailure) {
            output.warn("Update succeeded but could not finalize the queue: " + describe(finalizeFailure));
            removeRequestSafe(updPin);
        }
    }

    private HostUpdateApplyResult failAndCleanup(PinnedDirectory updPin, String targetVersion, String reason) {
        writeStatusSafe(updPin, UpdateState.FAILED, targetVersion, reason);
        removeRequestSafe(updPin);
        return HostUpdateApplyResult.failed(targetVersion, reason);
    }

    private void writeStatus(PinnedDirectory updPin, UpdateState state, String targetVersion, String detail)
            throws IOException {
        byte[] content = HostUpdateStatus.of(state, targetVersion, clock.instant(), detail).toPropertiesBytes();
        // the service writes into this folder too: the file gets its mode when it is created and is not changed after that
        updPin.writeAtomic(STATUS_FILE_NAME, NewFileMode.WORLD_READABLE_AS_MASKED, out -> out.write(content));
    }

    private void writeStatusSafe(PinnedDirectory updPin, UpdateState state, String targetVersion,
            String detail) {
        try {
            writeStatus(updPin, state, targetVersion, detail);
        } catch (IOException failure) {
            output.warn("Could not write status.properties: " + describe(failure));
        }
    }

    private void removeRequestSafe(PinnedDirectory updPin) {
        deleteEntrySafe(updPin, REQUEST_FILE_NAME);
    }

    private void deleteRecoveryMarkerSafe(PinnedDirectory libPin) {
        deleteEntrySafe(libPin, RECOVERY_MARKER_FILE);
    }

    private void deleteEntrySafe(PinnedDirectory pin, String name) {
        try {
            pin.deleteIfExists(name);
        } catch (IOException failure) {
            output.warn("Could not remove " + name + ": " + describe(failure));
        }
    }

    /** An update that leaves the services stopped still leaves them to start with the host. */
    private void releaseServicesSafe() {
        // the tools do not run while the thread is interrupted
        boolean interrupted = Thread.interrupted();
        try {
            serviceControl.releaseServices();
        } catch (IOException notReleased) {
            output.warn("A service may be left disabled: " + describe(notReleased) + ". Run the installer again.");
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void stopBestEffort(String mcpService, String adminService) {
        try {
            serviceControl.stopServices(mcpService, adminService);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            output.warn("Interrupted while stopping services during rollback");
        } catch (IOException failure) {
            output.warn("Failed to stop services during rollback: " + describe(failure));
        }
    }

    private void startBestEffort(String mcpService, String adminService) {
        try {
            serviceControl.startServices(mcpService, adminService);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            output.warn("Interrupted while restarting services after failure");
        } catch (IOException failure) {
            output.warn("Failed to restart services after failure: " + describe(failure));
        }
    }

    private void deleteWorkDir(Path workDir, Path lib) {
        if (!Objects.equals(workDir.getParent(), lib)) {
            output.warn("Refused cleanup outside installation directory");
            return;
        }
        try {
            FolderRemoval.remove(workDir);
        } catch (IOException cleanupFailure) {
            output.warn("Could not remove temporary update directory: " + describe(cleanupFailure));
        }
    }

    private void closeQuietly(@Nullable PinnedDirectory pin, String label) {
        if (pin == null) {
            return;
        }
        try {
            pin.close();
        } catch (IOException failure) {
            output.warn("Could not close pinned directory " + label + ": " + describe(failure));
        }
    }

    private void releaseLockQuietly(@Nullable FileLock lock) {
        if (lock == null) {
            return;
        }
        try {
            lock.release();
        } catch (IOException failure) {
            output.warn("Could not release updater lock: " + describe(failure));
        }
    }

    private void closeChannelQuietly(FileChannel channel) {
        try {
            channel.close();
        } catch (IOException failure) {
            output.warn("Could not close updater lock channel: " + describe(failure));
        }
    }

    private static @Nullable FileLock tryAcquireLock(FileChannel channel) throws IOException {
        try {
            return channel.tryLock();
        } catch (OverlappingFileLockException alreadyHeld) {
            return null;
        }
    }

    private static void verifyPlainJavaExecutable(Path javaPath) throws IOException {
        PathGuards.requireNoLinkAncestors(javaPath);
        BasicFileAttributes attrs = PathGuards.requireNotLink(javaPath);
        if (!attrs.isRegularFile()) {
            throw new IOException("Java executable is not a regular file");
        }
    }

    private static String formatPreflightFailure(Throwable failure) {
        String raw = failure.getMessage();
        if (raw == null || raw.isBlank()) {
            return "Schema preflight failed; see the host updater log";
        }
        String sanitized = HostUpdateStatus.sanitizeDetail(raw);
        if (sanitized.isEmpty()) {
            return "Schema preflight failed; see the host updater log";
        }
        if (sanitized.length() > MAX_PREFLIGHT_DETAIL_CHARS) {
            sanitized = sanitized.substring(0, MAX_PREFLIGHT_DETAIL_CHARS);
        }
        return "Schema preflight failed: " + sanitized;
    }

    /** The message of a failure; that of a file is often its path alone, and then the kind of the failure says what is wrong with it. */
    private static String describe(Throwable failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) {
            return failure.getClass().getSimpleName();
        }
        boolean pathAlone = failure instanceof FileSystemException file && file.getReason() == null;
        return HostUpdateStatus.sanitizeDetail(pathAlone ? failure.getClass().getSimpleName() + ": " + message : message);
    }

    private static String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    static void createPrivateDirectory(Path directory) throws IOException {
        if (PrivateFolder.ensure(directory, WindowsAccess::closedToThisProcess).isPresent()) {
            throw new IOException("Backup directory is exposed to another account");
        }
    }
}
