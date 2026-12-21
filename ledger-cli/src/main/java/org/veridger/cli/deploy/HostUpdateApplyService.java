// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.deploy;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;
import org.veridger.cli.CliOutput;
import org.veridger.cli.TemporaryFile;
import org.veridger.cli.secret.SystemProcessUser;
import org.veridger.files.FileKind;
import org.veridger.files.FileModes;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PrivateFolder;
import org.veridger.files.PrivateTemp;
import org.veridger.files.WellKnownAccount;
import org.veridger.release.ChecksumVerifier;
import org.veridger.release.ReleaseDownloader;
import org.veridger.release.SemVer;

/**
 * Orchestrates the privileged host update flow ({@code host-update apply}) uniformly on Linux and Windows using pinned
 * directory handles ({@link PinnedDirectory}), HTTPS-only release manifest verification ({@link ReleaseDownloader} and
 * {@link ChecksumVerifier}), schema preflight/backup/migration ({@link HostUpdateDatabaseOperations}), service control
 * ({@link HostUpdateServiceControl}), loopback health polling ({@link HostUpdateHealthProbe}), and rollback or
 * {@code RECOVERY_REQUIRED} handling.
 *
 * <p>Never trusts a {@code SHA256SUMS} file inside the service-writable update directory, enforces a monotonic version
 * floor against {@code <lib>/.installed-version} (or installed JAR manifests), verifies the Ed25519 SSH signature and
 * release binding line before reading any digest, and copies staged JARs into a private work directory before checking
 * digests or touching the installation directory.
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

    private static final Duration POLL_INTERVAL = Duration.ofSeconds(1);
    private static final long MAX_VERSION_FILE_BYTES = 4096L;
    private static final int MAX_JAR_MANIFEST_BYTES = 1024 * 1024;
    private static final int MAX_PREFLIGHT_DETAIL_CHARS = 200;
    private static final int COPY_BUFFER_BYTES = 64 * 1024;
    private static final Pattern STRICT_VERSION = Pattern.compile("^[0-9]+\\.[0-9]+\\.[0-9]+$");
    private static final Pattern IMPLEMENTATION_VERSION = Pattern.compile(
            "^Implementation-Version:\\s*([0-9]+\\.[0-9]+\\.[0-9]+)");
    private static final Pattern MANIFEST_LINE = Pattern.compile("^([0-9a-fA-F]{64})\\s+\\*?([A-Za-z0-9._-]+)$");
    private static final DateTimeFormatter BACKUP_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
            .withZone(ZoneOffset.UTC);

    /** Injectable wait hook so tests verify long health-wait ceilings deterministically without wall-clock sleep. */
    @FunctionalInterface
    interface Sleeper {
        void pause(Duration duration) throws InterruptedException;
    }

    /** Injectable creator for private backup directories inside {@code lib}. */
    @FunctionalInterface
    interface PrivateDirectoryCreator {
        void create(Path directory) throws IOException;
    }

    private final ReleaseDownloader downloader;
    private final ChecksumVerifier checksumVerifier;
    private final HostUpdateDatabaseOperations databaseOperations;
    private final HostUpdateServiceControl serviceControl;
    private final HostUpdateHealthProbe healthProbe;
    private final Clock clock;
    private final Sleeper sleeper;
    private final PrivateDirectoryCreator privateDirectoryCreator;
    private final CliOutput output;

    /**
     * Runs {@code host-update apply} using production defaults for HTTPS release downloads, signature verification,
     * database operations, service control, loopback health probes, and UTC clock.
     */
    public static HostUpdateApplyResult apply(HostUpdateApplyOptions options, CliOutput output) {
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(output, "output");
        try (ReleaseDownloader downloader = ReleaseDownloader.defaultDownloader();
                SystemHostUpdateHealthProbe healthProbe = SystemHostUpdateHealthProbe.defaultProbe()) {
            HostUpdateServiceControl serviceControl = new SystemHostUpdateServiceControl(
                    new SystemHostCommands(), options.lib());
            HostUpdateApplyService service = new HostUpdateApplyService(
                    downloader,
                    new ChecksumVerifier(),
                    HostUpdateDatabaseOperations.defaultOperations(),
                    serviceControl,
                    healthProbe,
                    Clock.systemUTC(),
                    HostUpdateApplyService::pauseInterruptibly,
                    HostUpdateApplyService::createPrivateDirectory,
                    output);
            return service.apply(options);
        }
    }

    HostUpdateApplyService(
            ReleaseDownloader downloader,
            ChecksumVerifier checksumVerifier,
            HostUpdateDatabaseOperations databaseOperations,
            HostUpdateServiceControl serviceControl,
            HostUpdateHealthProbe healthProbe,
            Clock clock,
            Sleeper sleeper,
            PrivateDirectoryCreator privateDirectoryCreator,
            CliOutput output) {
        this.downloader = Objects.requireNonNull(downloader, "downloader");
        this.checksumVerifier = Objects.requireNonNull(checksumVerifier, "checksumVerifier");
        this.databaseOperations = Objects.requireNonNull(databaseOperations, "databaseOperations");
        this.serviceControl = Objects.requireNonNull(serviceControl, "serviceControl");
        this.healthProbe = Objects.requireNonNull(healthProbe, "healthProbe");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
        this.privateDirectoryCreator = Objects.requireNonNull(privateDirectoryCreator, "privateDirectoryCreator");
        this.output = Objects.requireNonNull(output, "output");
    }

    /** Executes one host update cycle against {@code options}. */
    public HostUpdateApplyResult apply(HostUpdateApplyOptions options) {
        Objects.requireNonNull(options, "options");
        Path lib;
        Path etc;
        try {
            // Walk paths as supplied before normalizing so a link followed by ".." cannot bypass ancestor checks.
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
                stageAndVerifyJars(stagedPin, workDir, request, manifestDigests);
            } catch (IOException | IllegalArgumentException failure) {
                return failAndCleanup(updPin, targetVersion, describe(failure));
            }

            HostUpdateDatabaseOperations.Plan plan;
            try {
                plan = databaseOperations.plan(lib, workDir, etc);
            } catch (IOException | IllegalArgumentException failure) {
                return failAndCleanup(updPin, targetVersion, formatPreflightFailure(failure));
            }
            if (plan == null) {
                return failAndCleanup(updPin, targetVersion, "Invalid schema update plan");
            }

            Path backupDir = lib.resolve("backup-" + BACKUP_STAMP.format(clock.instant()) + "." + shortId());
            try {
                privateDirectoryCreator.create(backupDir);
                backupExistingJars(libPin, backupDir);
            } catch (IOException failure) {
                return failAndCleanup(updPin, targetVersion, "Failed to back up existing JARs: " + describe(failure));
            }

            return executeSwapAndVerify(options, lib, libPin, updPin, stagedPin, workDir, backupDir, targetVersion, plan);
        } finally {
            closeQuietly(stagedPin, STAGED_DIR_NAME);
        }
    }

    private @Nullable HostUpdateApplyResult checkRecoveryMarker(Path lib, PinnedDirectory libPin,
            PinnedDirectory updPin, String targetVersion) {
        try {
            if (libPin.listNames().contains(RECOVERY_MARKER_FILE)) {
                Path recovery = lib.resolve(RECOVERY_MARKER_FILE);
                String message = "Resolve the previous schema update using " + recovery + " before retrying";
                writeStatusSafe(updPin, HostUpdateStatus.State.RECOVERY_REQUIRED, targetVersion, message);
                removeRequestSafe(updPin);
                return HostUpdateApplyResult.recoveryRequired(targetVersion, message);
            }
            return null;
        } catch (IOException failure) {
            return failAndCleanup(updPin, targetVersion,
                    "Could not inspect schema recovery marker: " + describe(failure));
        }
    }

    private Map<String, String> fetchAndVerifyManifest(String repository, String expectedTag) throws IOException {
        URI sumsUri = URI.create("https://github.com/" + repository + "/releases/download/" + expectedTag + "/"
                + SUMS_FILE_NAME);
        URI sigUri = URI.create("https://github.com/" + repository + "/releases/download/" + expectedTag + "/"
                + SUMS_SIG_FILE_NAME);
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
        String sumsText = decodeStrictUtf8(sumsBytes, SUMS_FILE_NAME);
        checksumVerifier.verifyManifestRelease(sumsText, expectedTag);
        rejectDuplicateManifestEntries(sumsText);
        return checksumVerifier.parseManifest(sumsText);
    }

    private void stageAndVerifyJars(PinnedDirectory stagedPin, Path workDir, HostUpdateRequest request,
            Map<String, String> manifestDigests) throws IOException {
        for (String jar : HostUpdateApplyOptions.SERVER_JARS) {
            String manifestHash = manifestDigests.get(jar);
            if (manifestHash == null) {
                throw new IOException("SHA256SUMS missing entry for " + jar);
            }
            String requestHash = request.sha256ByJar().get(jar);
            if (requestHash == null) {
                throw new IOException("request.properties missing sha256 entry for " + jar);
            }
            byte[] bytes;
            try {
                bytes = stagedPin.readAllBytes(jar, HostUpdateApplyOptions.MAX_JAR_BYTES);
            } catch (IOException missingOrUnsafe) {
                throw new IOException("Missing, oversized, or unsafe staged jar: " + jar, missingOrUnsafe);
            }
            Path destination = workDir.resolve(jar);
            writePrivateFile(destination, bytes);
            checksumVerifier.verify(destination, manifestHash);
            checksumVerifier.verify(destination, requestHash);
        }
    }

    private HostUpdateApplyResult executeSwapAndVerify(
            HostUpdateApplyOptions options,
            Path lib,
            PinnedDirectory libPin,
            PinnedDirectory updPin,
            PinnedDirectory stagedPin,
            Path workDir,
            Path backupDir,
            String targetVersion,
            HostUpdateDatabaseOperations.Plan plan) {
        String mcpService = options.mcpServiceName();
        String adminService = options.adminServiceName();
        boolean servicesStopped = false;
        boolean replacing = false;
        boolean schemaStarted = false;
        boolean recoveryWritten = false;
        try {
            serviceControl.stopServices(mcpService, adminService);
            servicesStopped = true;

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
            for (String jar : HostUpdateApplyOptions.SERVER_JARS) {
                replaceReadableInLib(libPin, workDir.resolve(jar), jar);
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
            libPin.deleteIfExists(RECOVERY_MARKER_FILE);
            recoveryWritten = false;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return handleFailure(options, libPin, updPin, backupDir, targetVersion, "Host update was interrupted",
                    servicesStopped, replacing, schemaStarted, recoveryWritten);
        } catch (IOException | IllegalArgumentException failure) {
            return handleFailure(options, libPin, updPin, backupDir, targetVersion, describe(failure),
                    servicesStopped, replacing, schemaStarted, recoveryWritten);
        }

        String successDetail = "Updated and verified both /healthz endpoints";
        finalizeQueueSuccess(updPin, stagedPin, targetVersion, successDetail);
        return HostUpdateApplyResult.succeeded(targetVersion, successDetail);
    }

    private HostUpdateApplyResult handleFailure(
            HostUpdateApplyOptions options,
            PinnedDirectory libPin,
            PinnedDirectory updPin,
            Path backupDir,
            String targetVersion,
            String reason,
            boolean servicesStopped,
            boolean replacing,
            boolean schemaStarted,
            boolean recoveryWritten) {
        String mcpService = options.mcpServiceName();
        String adminService = options.adminServiceName();

        if (schemaStarted) {
            stopBestEffort(mcpService, adminService);
            String detail = reason + "; database backup and logs: " + backupDir;
            writeStatusSafe(updPin, HostUpdateStatus.State.RECOVERY_REQUIRED, targetVersion, detail);
            removeRequestSafe(updPin);
            return HostUpdateApplyResult.recoveryRequired(targetVersion, detail);
        }

        if (replacing) {
            stopBestEffort(mcpService, adminService);
            String restoreProblem = restoreBackedUpJars(libPin, backupDir);
            if (restoreProblem != null) {
                String detail = reason + "; rollback failed (" + restoreProblem + "); backup: " + backupDir;
                writeStatusSafe(updPin, HostUpdateStatus.State.RECOVERY_REQUIRED, targetVersion, detail);
                removeRequestSafe(updPin);
                return HostUpdateApplyResult.recoveryRequired(targetVersion, detail);
            }
            try {
                serviceControl.startServices(mcpService, adminService);
                waitForBothHealthy(options, mcpService, adminService);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                String detail = reason + "; interrupted while verifying rolled-back services; backup: " + backupDir;
                writeStatusSafe(updPin, HostUpdateStatus.State.RECOVERY_REQUIRED, targetVersion, detail);
                removeRequestSafe(updPin);
                return HostUpdateApplyResult.recoveryRequired(targetVersion, detail);
            } catch (IOException | IllegalArgumentException recoveryFailure) {
                String detail = reason + "; rolled-back services failed to recover (" + describe(recoveryFailure)
                        + "); backup: " + backupDir;
                writeStatusSafe(updPin, HostUpdateStatus.State.RECOVERY_REQUIRED, targetVersion, detail);
                removeRequestSafe(updPin);
                return HostUpdateApplyResult.recoveryRequired(targetVersion, detail);
            }
            if (recoveryWritten) {
                deleteRecoveryMarkerSafe(libPin);
            }
            writeStatusSafe(updPin, HostUpdateStatus.State.ROLLED_BACK, targetVersion, reason);
            removeRequestSafe(updPin);
            return HostUpdateApplyResult.rolledBack(targetVersion, reason);
        }

        if (servicesStopped) {
            startBestEffort(mcpService, adminService);
        }
        if (recoveryWritten) {
            deleteRecoveryMarkerSafe(libPin);
        }
        writeStatusSafe(updPin, HostUpdateStatus.State.FAILED, targetVersion, reason);
        removeRequestSafe(updPin);
        return HostUpdateApplyResult.failed(targetVersion, reason);
    }

    private void waitForBothHealthy(HostUpdateApplyOptions options, String mcpService, String adminService)
            throws IOException, InterruptedException {
        waitForHealth(mcpService, options.mcpPort(), "MCP", options.healthCeiling());
        waitForHealth(adminService, options.adminPort(), "Admin", options.healthCeiling());
    }

    private void waitForHealth(String serviceName, int port, String label, Duration ceiling)
            throws IOException, InterruptedException {
        HostUpdateServiceControl.ServiceState initial = queryStateOrUnknown(serviceName);
        long restartsAtStart = initial.restartCount();
        Instant startedAt = clock.instant();
        while (true) {
            HostUpdateHealthProbe.ProbeResult probe = healthProbe.probe(port);
            if (probe.up()) {
                return;
            }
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
            Duration elapsed = Duration.between(startedAt, clock.instant());
            if (elapsed.compareTo(ceiling) >= 0) {
                throw new IOException(label + " service " + serviceName
                        + " is still running but /healthz did not return UP within the "
                        + ceiling.toSeconds() + "s safety ceiling");
            }
            Duration remaining = ceiling.minus(elapsed);
            Duration pause = remaining.compareTo(POLL_INTERVAL) < 0 ? remaining : POLL_INTERVAL;
            sleeper.pause(pause);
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
            String raw = decodeStrictUtf8(bytes, INSTALLED_VERSION_FILE).strip();
            if (!STRICT_VERSION.matcher(raw).matches()) {
                throw new IOException(INSTALLED_VERSION_FILE + " names no version X.Y.Z");
            }
            return SemVer.parse(raw);
        }
        for (String jar : List.of(DeployLayout.ADMIN_JAR, DeployLayout.CLI_JAR)) {
            if (!entries.contains(jar)) {
                continue;
            }
            if (!libPin.isRegularFile(jar)) {
                throw new IOException("Refused non-regular installed jar: " + jar);
            }
            libPin.verifyUnchanged();
            Path jarPath = lib.resolve(jar);
            PathGuards.requireNotLink(jarPath);
            Optional<SemVer> fromManifest = readManifestVersion(jarPath);
            if (fromManifest.isPresent()) {
                return fromManifest;
            }
        }
        return Optional.empty();
    }

    private static Optional<SemVer> readManifestVersion(Path jarPath) throws IOException {
        try (ZipFile archive = new ZipFile(jarPath.toFile())) {
            ZipEntry entry = archive.getEntry("META-INF/MANIFEST.MF");
            if (entry == null) {
                return Optional.empty();
            }
            byte[] manifestBytes;
            try (InputStream stream = archive.getInputStream(entry)) {
                manifestBytes = stream.readNBytes(MAX_JAR_MANIFEST_BYTES + 1);
            }
            if (manifestBytes.length > MAX_JAR_MANIFEST_BYTES) {
                throw new IOException("JAR manifest exceeds size limit");
            }
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(new ByteArrayInputStream(manifestBytes), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    Matcher matcher = IMPLEMENTATION_VERSION.matcher(line);
                    if (matcher.find()) {
                        return SemVer.parse(matcher.group(1));
                    }
                }
            }
            return Optional.empty();
        }
    }

    private static void backupExistingJars(PinnedDirectory libPin, Path backupDir) throws IOException {
        for (String jar : HostUpdateApplyOptions.SERVER_JARS) {
            byte[] bytes = libPin.readAllBytes(jar, HostUpdateApplyOptions.MAX_JAR_BYTES);
            writePrivateFile(backupDir.resolve(jar), bytes);
        }
    }

    private @Nullable String restoreBackedUpJars(PinnedDirectory libPin, Path backupDir) {
        String firstProblem = null;
        for (String jar : HostUpdateApplyOptions.SERVER_JARS) {
            try {
                replaceReadableInLib(libPin, backupDir.resolve(jar), jar);
            } catch (IOException failure) {
                if (firstProblem == null) {
                    firstProblem = jar + ": " + describe(failure);
                }
                output.warn("Rollback failed to restore " + jar + ": " + describe(failure));
            }
        }
        return firstProblem;
    }

    private static void writeInstalledVersion(PinnedDirectory libPin, String targetVersion) throws IOException {
        String tempName = ".installed-version-" + UUID.randomUUID() + ".tmp";
        Path tempPath = libPin.path().resolve(tempName);
        byte[] content = (targetVersion + "\n").getBytes(StandardCharsets.UTF_8);
        boolean moved = false;
        IOException primary = null;
        try {
            writeNewReadableFile(tempPath, content, true);
            libPin.verifyUnchanged();
            libPin.moveWithin(tempName, INSTALLED_VERSION_FILE);
            moved = true;
        } catch (IOException failure) {
            primary = failure;
            throw failure;
        } finally {
            if (!moved) {
                deleteTempInPin(libPin, tempName, primary);
            }
        }
    }

    private static void replaceReadableInLib(PinnedDirectory libPin, Path source, String targetName)
            throws IOException {
        String tempName = ".upd-" + UUID.randomUUID() + ".tmp";
        Path tempPath = libPin.path().resolve(tempName);
        boolean moved = false;
        IOException primary = null;
        try {
            copyNewReadableFile(source, tempPath);
            libPin.verifyUnchanged();
            libPin.moveWithin(tempName, targetName);
            moved = true;
        } catch (IOException failure) {
            primary = failure;
            throw failure;
        } finally {
            if (!moved) {
                deleteTempInPin(libPin, tempName, primary);
            }
        }
    }

    private static void copyNewReadableFile(Path source, Path destination) throws IOException {
        try (InputStream in = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS);
                FileChannel out = FileChannel.open(
                        destination,
                        Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                        FileModes.creation(destination.getParent(), FileModes.WORLD_READABLE))) {
            byte[] buffer = new byte[COPY_BUFFER_BYTES];
            while (true) {
                int read = in.read(buffer);
                if (read < 0) {
                    break;
                }
                if (read == 0) {
                    continue;
                }
                writeFully(out, ByteBuffer.wrap(buffer, 0, read));
            }
            out.force(true);
        }
        // POSIX creation modes are masked by process umask; lib is admin/root-owned so apply 0644 explicitly before swap.
        FileModes.apply(destination, FileModes.WORLD_READABLE);
    }

    private static void writePrivateFile(Path target, byte[] content) throws IOException {
        try (TemporaryFile temp = new TemporaryFile(PrivateTemp.file(target.getParent(), ".upd-", ".tmp"))) {
            temp.writeDurably(content);
            Files.move(temp.path(), target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            temp.moved();
        }
    }

    private static void writeNewReadableFile(Path target, byte[] content, boolean applyExactMode) throws IOException {
        try (FileChannel channel = FileChannel.open(
                target,
                Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                FileModes.creation(target.getParent(), FileModes.WORLD_READABLE))) {
            writeFully(channel, ByteBuffer.wrap(content));
            channel.force(true);
        }
        if (applyExactMode) {
            FileModes.apply(target, FileModes.WORLD_READABLE);
        }
    }

    private static void writeFully(FileChannel channel, ByteBuffer buffer) throws IOException {
        long remaining = buffer.remaining();
        while (remaining > 0) {
            remaining -= channel.write(buffer);
        }
    }

    private void finalizeQueueSuccess(PinnedDirectory updPin, PinnedDirectory stagedPin, String targetVersion,
            String detail) {
        try {
            writeStatus(updPin, HostUpdateStatus.State.SUCCEEDED, targetVersion, detail);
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
        writeStatusSafe(updPin, HostUpdateStatus.State.FAILED, targetVersion, reason);
        removeRequestSafe(updPin);
        return HostUpdateApplyResult.failed(targetVersion, reason);
    }

    private void writeStatus(PinnedDirectory updPin, HostUpdateStatus.State state, String targetVersion, String detail)
            throws IOException {
        byte[] content = HostUpdateStatus.of(state, targetVersion, clock.instant(), detail).toPropertiesBytes();
        if (FileKind.of(updPin.path()) == FileKind.POSIX) {
            // Avoid post-create chmod inside the service-writable update directory; rely on creation mode and umask.
            String tempName = ".status-" + UUID.randomUUID() + ".tmp";
            Path tempPath = updPin.path().resolve(tempName);
            boolean moved = false;
            IOException primary = null;
            try {
                writeNewReadableFile(tempPath, content, false);
                updPin.verifyUnchanged();
                updPin.moveWithin(tempName, STATUS_FILE_NAME);
                moved = true;
            } catch (IOException failure) {
                primary = failure;
                throw failure;
            } finally {
                if (!moved) {
                    deleteTempInPin(updPin, tempName, primary);
                }
            }
            return;
        }
        updPin.writeAtomic(STATUS_FILE_NAME, content);
    }

    private void writeStatusSafe(PinnedDirectory updPin, HostUpdateStatus.State state, String targetVersion,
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
            deleteRecursivelyNoFollow(workDir);
        } catch (IOException cleanupFailure) {
            output.warn("Could not remove temporary update directory: " + describe(cleanupFailure));
        }
    }

    private static void deleteRecursivelyNoFollow(Path path) throws IOException {
        Optional<BasicFileAttributes> attrs = readAttributesIfPresent(path);
        if (attrs.isEmpty()) {
            return;
        }
        BasicFileAttributes current = attrs.orElseThrow();
        if (current.isDirectory() && !PathGuards.isLinkOrReparse(current)) {
            try (DirectoryStream<Path> children = Files.newDirectoryStream(path)) {
                for (Path child : children) {
                    deleteRecursivelyNoFollow(child);
                }
            }
        }
        Files.deleteIfExists(path);
    }

    private static Optional<BasicFileAttributes> readAttributesIfPresent(Path path) throws IOException {
        try {
            return Optional.of(Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS));
        } catch (java.nio.file.NoSuchFileException missing) {
            return Optional.empty();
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

    private static void deleteTempInPin(PinnedDirectory pin, String tempName, @Nullable IOException primary) {
        try {
            pin.deleteIfExists(tempName);
        } catch (IOException cleanupFailure) {
            if (primary != null) {
                primary.addSuppressed(cleanupFailure);
            }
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

    private static void rejectDuplicateManifestEntries(String manifestText) throws IOException {
        Set<String> seen = new HashSet<>();
        for (String raw : manifestText.split("\\R")) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            Matcher matcher = MANIFEST_LINE.matcher(line);
            if (matcher.matches() && !seen.add(matcher.group(2))) {
                throw new IOException("Duplicate SHA256SUMS entry: " + matcher.group(2));
            }
        }
    }

    private static String decodeStrictUtf8(byte[] bytes, String label) throws IOException {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException invalid) {
            throw new IOException(label + " is not valid UTF-8", invalid);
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

    private static String describe(Throwable failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) {
            return failure.getClass().getSimpleName();
        }
        return HostUpdateStatus.sanitizeDetail(message);
    }

    private static String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    private static void pauseInterruptibly(Duration duration) throws InterruptedException {
        if (duration.isZero() || duration.isNegative()) {
            return;
        }
        if (new CountDownLatch(1).await(duration.toNanos(), TimeUnit.NANOSECONDS)) {
            throw new IllegalStateException("unexpected latch countdown");
        }
    }

    private static void createPrivateDirectory(Path directory) throws IOException {
        if (PrivateFolder.ensure(directory, fileSystem -> {
            var accounts = new SystemHostAccounts();
            var system = accounts.wellKnown(fileSystem, WellKnownAccount.SYSTEM);
            var admins = accounts.wellKnown(fileSystem, WellKnownAccount.ADMINISTRATORS);
            var process = new SystemProcessUser().current(fileSystem);
            return WindowsAccess.closedWith(system, admins, process, WindowsAccess.FULL);
        }).isPresent()) {
            throw new IOException("Backup directory is exposed to another account");
        }
    }
}
