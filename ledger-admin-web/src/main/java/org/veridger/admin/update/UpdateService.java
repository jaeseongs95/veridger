// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import java.io.IOException;
import java.io.Serial;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.info.BuildProperties;
import org.springframework.stereotype.Service;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.release.ChecksumMismatchException;
import org.veridger.release.ChecksumVerifier;
import org.veridger.release.SemVer;

/**
 * Orchestrates Veridger release checks, schema-compatibility gating, verification of the release signature of
 * {@code SHA256SUMS} and of the SHA-256 digest of every artifact, and staging of least-privilege OS update requests.
 */
@Service
public final class UpdateService {

    /** Server JARs downloaded, verified against {@code SHA256SUMS}, and staged for host update. */
    public static final List<String> SERVER_JARS = List.of(
            "ledger-cli.jar", "ledger-mcp-server.jar", "ledger-admin-web.jar");
    private static final String SHA256SUMS = "SHA256SUMS";
    /** The OpenSSH signature of {@code SHA256SUMS}, made with the release key by the release workflow. */
    private static final String SHA256SUMS_SIGNATURE = "SHA256SUMS.sig";
    private static final long MAX_SUMS_BYTES = 1_048_576L;
    private static final long MAX_SIGNATURE_BYTES = 16_384L;
    private static final long MAX_JAR_BYTES = 134_217_728L;
    private static final Duration INSPECT_CACHE_TTL = Duration.ofMinutes(5);

    /** A release asset (the manifest, its signature or a jar) could not be downloaded. */
    private static final String ERROR_DOWNLOAD = "updates.error.downloadFailed";
    /** The verification directory, a downloaded file, or the staged request could not be written or read on the disk. */
    private static final String ERROR_STAGING = "updates.error.stagingFailed";
    /** The signed manifest has a line that is not a digest line, or does not list a server jar. */
    private static final String ERROR_MANIFEST = "updates.error.manifestInvalid";
    /** A downloaded jar is not the one whose SHA-256 the signed manifest lists. */
    private static final String ERROR_CHECKSUM = "updates.error.checksumFailed";
    /** The manifest is not signed with the release key, or is signed for another release. */
    private static final String ERROR_SIGNATURE = "updates.error.signatureFailed";
    /** The signed manifest does not say which schema version the release needs. */
    private static final String ERROR_SCHEMA_UNKNOWN = "updates.error.schemaUnknown";
    /** The release needs a schema migration or a major upgrade that the one-click update does not do on this host. */
    private static final String ERROR_SCHEMA_REQUIRED = "updates.error.schemaRequired";
    /** A failure of this service itself: the background task was refused, or it ended with an unexpected exception. */
    private static final String ERROR_INTERNAL = "updates.error.internal";

    private record CachedRelease(ReleaseInfo release, Instant expiresAt) {
    }

    private static final Logger LOG = LoggerFactory.getLogger(UpdateService.class);

    /** High-level availability classification shown on {@code /updates}. */
    public enum Availability {
        DISABLED,
        UP_TO_DATE,
        UPDATE_AVAILABLE,
        SCHEMA_MIGRATION_REQUIRED,
        CHECK_FAILED
    }

    /**
     * Complete view model rendered on {@code /updates}. The schema version a release needs is signed in its
     * {@code SHA256SUMS}, which is downloaded and verified only when the update is applied; the view classifies the release
     * by its version, and an update that needs a newer schema is refused after that verification.
     */
    public record UpdateView(String currentVersion, int currentSchemaVersion, String repository,
            Availability availability, String latestVersion, String releaseUrl,
            boolean canApply, UpdateStatus queueStatus, String stagingErrorKey) {
    }

    /** Lightweight JSON snapshot returned by {@code GET /updates/status} without querying GitHub. */
    public record StatusSnapshot(String currentVersion, String state, String targetVersion, String updatedAt,
            String detail, String errorKey, boolean inProgress) {
    }

    /** Result of one owner-initiated {@code POST /updates/apply} attempt. */
    public record ApplyResult(boolean accepted, String flashKey, String targetVersion) {
    }

    private record StagingState(boolean active, String targetVersion, Instant updatedAt, String errorKey) {
    }

    private record EffectiveQueue(UpdateStatus status, String errorKey) {
    }

    private final LedgerAdminProperties.Update config;
    private final String currentVersion;
    private final SchemaVersionSource schema;
    private final ReleaseClient releases;
    private final ChecksumVerifier verifier;
    private final UpdateQueue queue;
    private final Clock clock;
    private final Executor backgroundExecutor;
    private final ReentrantLock applyLock = new ReentrantLock();
    private final Object stagingLock = new Object();
    private final AtomicReference<@Nullable CachedRelease> latestCache = new AtomicReference<>();
    private final AtomicReference<@Nullable StagingState> stagingState = new AtomicReference<>();

    /**
     * The service of the application, whose version is the one of the build (the configured version when the build
     * information names none). The staging runs on the task executor of Spring ({@code applicationTaskExecutor}: with
     * {@code spring.threads.virtual.enabled} a virtual thread per task), whose threads and shutdown Spring owns, as for the
     * other background work of the application.
     */
    public UpdateService(LedgerAdminProperties properties, SchemaVersionSource schema, ReleaseClient releases,
            ChecksumVerifier verifier, UpdateQueue queue, Clock clock, BuildProperties build,
            @Qualifier("applicationTaskExecutor") Executor backgroundExecutor) {
        Objects.requireNonNull(properties, "properties");
        Objects.requireNonNull(build, "build");
        this.config = properties.update();
        this.currentVersion = Objects.requireNonNullElse(build.getVersion(), config.currentVersion());
        this.schema = Objects.requireNonNull(schema, "schema");
        this.releases = Objects.requireNonNull(releases, "releases");
        this.verifier = Objects.requireNonNull(verifier, "verifier");
        this.queue = Objects.requireNonNull(queue, "queue");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.backgroundExecutor = Objects.requireNonNull(backgroundExecutor, "backgroundExecutor");
    }

    /**
     * Evaluates current version, host updater status, and latest release availability without mutating anything.
     * Caches successful GitHub release metadata per service instance for {@link #INSPECT_CACHE_TTL} (using the
     * injected {@link Clock}, no {@code ThreadLocal} or mutable static) to avoid rate-limiting and repeated HTTPS
     * round-trips on page reloads; failed checks are never cached.
     */
    public UpdateView inspect() {
        EffectiveQueue effective = effectiveQueue();
        UpdateStatus status = effective.status();
        int currentSchema = schema.current();
        if (!config.enabled()) {
            return new UpdateView(currentVersion, currentSchema, config.repository(),
                    Availability.DISABLED, "", "", false, status, effective.errorKey());
        }
        SemVer current = SemVer.parse(currentVersion).orElse(new SemVer(0, 0, 0));
        ReleaseInfo latest;
        try {
            latest = latestCached();
        } catch (IOException e) {
            LOG.warn("could not check latest Veridger release for {}", config.repository(), e);
            return new UpdateView(currentVersion, currentSchema, config.repository(),
                    Availability.CHECK_FAILED, "", "", false, status, effective.errorKey());
        }
        Availability availability = classify(current, latest);
        boolean canApply = availability == Availability.UPDATE_AVAILABLE
                && status.state() != UpdateStatus.State.STAGING
                && status.state() != UpdateStatus.State.PENDING
                && status.state() != UpdateStatus.State.RECOVERY_REQUIRED
                && status.state() != UpdateStatus.State.UNKNOWN;
        return new UpdateView(currentVersion, currentSchema, config.repository(),
                availability, latest.version().text(), latest.htmlUrl(), canApply, status, effective.errorKey());
    }

    /** Returns the current host-updater and background-staging state without calling GitHub. */
    public StatusSnapshot statusSnapshot() {
        EffectiveQueue effective = effectiveQueue();
        UpdateStatus status = effective.status();
        boolean inProgress = status.state() == UpdateStatus.State.STAGING
                || status.state() == UpdateStatus.State.PENDING;
        return new StatusSnapshot(currentVersion, status.state().name(), status.targetVersion(),
                status.updatedAt(), status.detail(), effective.errorKey(), inProgress);
    }

    /**
     * Accepts an owner-initiated update immediately and runs download, signature/SHA-256 verification, and staging on
     * the background executor so {@code POST /updates/apply} gives immediate feedback.
     */
    public ApplyResult startApplyLatest(OwnerIdentity actor) {
        if (!config.enabled()) {
            return new ApplyResult(false, "updates.error.disabled", "");
        }
        String target;
        synchronized (stagingLock) {
            StagingState current = stagingState.get();
            if (current != null && current.active()) {
                return new ApplyResult(false, "updates.error.alreadyPending", current.targetVersion());
            }
            ApplyResult queued = refusedByQueue(queue.readStatus());
            if (queued != null) {
                return queued;
            }
            ReleaseInfo latest;
            try {
                latest = latestCached();
            } catch (IOException e) {
                LOG.warn("update aborted before staging: could not check latest release", e);
                return new ApplyResult(false, "updates.error.checkFailed", "");
            }
            ApplyResult notNewer = refusedByRelease(latest);
            if (notNewer != null) {
                return notNewer;
            }
            target = latest.version().text();
            stagingState.set(new StagingState(true, target, clock.instant(), ""));
        }
        try {
            backgroundExecutor.execute(() -> runBackgroundApply(actor, target));
        } catch (RejectedExecutionException rejected) {
            LOG.warn("update staging executor rejected background task", rejected);
            stagingState.set(new StagingState(false, target, clock.instant(), ERROR_INTERNAL));
            return new ApplyResult(false, ERROR_INTERNAL, target);
        }
        return new ApplyResult(true, "updates.flash.started", target);
    }

    /**
     * The refusal of an update while the host updater has one pending or needs a recovery, or while its recorded state
     * cannot be read; none otherwise.
     */
    private static @Nullable ApplyResult refusedByQueue(UpdateStatus status) {
        return switch (status.state()) {
            case PENDING -> new ApplyResult(false, "updates.error.alreadyPending", status.targetVersion());
            case RECOVERY_REQUIRED -> new ApplyResult(false, "updates.queue.RECOVERY_REQUIRED", status.targetVersion());
            case UNKNOWN -> new ApplyResult(false, "updates.queue.UNKNOWN", status.targetVersion());
            default -> null;
        };
    }

    /** The refusal of {@code latest} when it is not newer or is a major upgrade, which only the installer does; none otherwise. */
    private @Nullable ApplyResult refusedByRelease(ReleaseInfo latest) {
        SemVer current = SemVer.parse(currentVersion).orElse(new SemVer(0, 0, 0));
        return switch (classify(current, latest)) {
            case UP_TO_DATE -> new ApplyResult(false, "updates.error.upToDate", latest.version().text());
            case SCHEMA_MIGRATION_REQUIRED -> new ApplyResult(false, ERROR_SCHEMA_REQUIRED, latest.version().text());
            default -> null;
        };
    }

    /**
     * Applies the update on the background executor and records how it ended. The failure keeps the version that was
     * accepted for staging when the answer names none (the release feed could not be read again).
     */
    private void runBackgroundApply(OwnerIdentity actor, String target) {
        try {
            ApplyResult result = applyLatest(actor);
            if (result.accepted()) {
                stagingState.set(null);
            } else {
                String failedTarget = result.targetVersion().isEmpty() ? target : result.targetVersion();
                stagingState.set(new StagingState(false, failedTarget, clock.instant(), result.flashKey()));
            }
        } catch (RuntimeException unexpected) {
            LOG.warn("unexpected error while staging Veridger update {}", target, unexpected);
            stagingState.set(new StagingState(false, target, clock.instant(), ERROR_INTERNAL));
        }
    }

    private EffectiveQueue effectiveQueue() {
        UpdateStatus fileStatus = queue.readStatus();
        StagingState st = stagingState.get();
        if (st == null) {
            return new EffectiveQueue(fileStatus, "");
        }
        if (st.active()) {
            return new EffectiveQueue(
                    new UpdateStatus(UpdateStatus.State.STAGING, st.targetVersion(), st.updatedAt().toString(), ""),
                    "");
        }
        if (!st.errorKey().isEmpty()
                && fileStatus.state() != UpdateStatus.State.PENDING
                && fileStatus.state() != UpdateStatus.State.RECOVERY_REQUIRED
                && fileStatus.state() != UpdateStatus.State.UNKNOWN
                && !isFileStatusNewer(fileStatus, st.updatedAt())) {
            return new EffectiveQueue(
                    new UpdateStatus(UpdateStatus.State.FAILED, st.targetVersion(), st.updatedAt().toString(), ""),
                    st.errorKey());
        }
        return new EffectiveQueue(fileStatus, "");
    }

    private static boolean isFileStatusNewer(UpdateStatus fileStatus, Instant stagingUpdatedAt) {
        if (fileStatus.updatedAt().isBlank()) {
            return false;
        }
        try {
            return Instant.parse(fileStatus.updatedAt()).isAfter(stagingUpdatedAt);
        } catch (DateTimeParseException ignored) {
            return false;
        }
    }

    private ReleaseInfo latestCached() throws IOException {
        Instant now = clock.instant();
        CachedRelease cached = latestCache.get();
        if (cached != null && now.isBefore(cached.expiresAt())) {
            return cached.release();
        }
        ReleaseInfo fresh = releases.fetchLatest();
        latestCache.set(new CachedRelease(fresh, now.plus(INSPECT_CACHE_TTL)));
        return fresh;
    }

    /**
     * Re-fetches the latest release, verifies the signature of its {@code SHA256SUMS}, the schema version that the signed
     * manifest names and every SHA-256 digest against it, and atomically stages the update request for the host updater.
     * Each kind of failure has its own message key, and the answer keeps the version of the release.
     */
    public ApplyResult applyLatest(OwnerIdentity actor) {
        if (!config.enabled()) {
            return new ApplyResult(false, "updates.error.disabled", "");
        }
        applyLock.lock();
        try {
            return applyLatestLocked(actor);
        } finally {
            applyLock.unlock();
        }
    }

    private ApplyResult applyLatestLocked(OwnerIdentity actor) {
        ApplyResult queued = refusedByQueue(queue.readStatus());
        if (queued != null) {
            return queued;
        }
        ReleaseInfo latest;
        try {
            latest = releases.fetchLatest();
            latestCache.set(new CachedRelease(latest, clock.instant().plus(INSPECT_CACHE_TTL)));
        } catch (IOException e) {
            LOG.warn("update aborted: could not fetch latest release", e);
            return new ApplyResult(false, "updates.error.checkFailed", "");
        }
        ApplyResult notNewer = refusedByRelease(latest);
        if (notNewer != null) {
            return notNewer;
        }

        Map<String, ReleaseAsset> assetByName = new LinkedHashMap<>();
        for (ReleaseAsset asset : latest.assets()) {
            assetByName.put(asset.name(), asset);
        }
        ReleaseAsset sumsAsset = assetByName.get(SHA256SUMS);
        if (sumsAsset == null) {
            LOG.warn("update aborted: release {} is missing {}", latest.tagName(), SHA256SUMS);
            return new ApplyResult(false, "updates.error.missingAssets", latest.version().text());
        }
        ReleaseAsset signatureAsset = assetByName.get(SHA256SUMS_SIGNATURE);
        if (signatureAsset == null) {
            LOG.warn("update aborted: release {} is not signed ({} is missing)", latest.tagName(), SHA256SUMS_SIGNATURE);
            return new ApplyResult(false, ERROR_SIGNATURE, latest.version().text());
        }
        Map<String, ReleaseAsset> jarAssets = new LinkedHashMap<>();
        for (String jarName : SERVER_JARS) {
            ReleaseAsset asset = assetByName.get(jarName);
            if (asset == null) {
                LOG.warn("update aborted: release {} is missing {}", latest.tagName(), jarName);
                return new ApplyResult(false, "updates.error.missingAssets", latest.version().text());
            }
            jarAssets.put(jarName, asset);
        }

        String target = latest.version().text();
        Path tempDir = null;
        try {
            String sumsText = verifiedManifest(latest, sumsAsset, signatureAsset);
            ApplyResult schemaRefusal = refusedBySchema(sumsText, target);
            if (schemaRefusal != null) {
                return schemaRefusal;
            }
            Map<String, String> expectedHashes = parsedManifest(sumsText);
            tempDir = verificationDirectory();
            Map<String, Path> downloaded = new LinkedHashMap<>();
            Map<String, String> verifiedHashes = new LinkedHashMap<>();
            for (Map.Entry<String, ReleaseAsset> entry : jarAssets.entrySet()) {
                String jarName = entry.getKey();
                String expected = expectedHashes.get(jarName);
                if (expected == null) {
                    throw new ApplyFailure(ERROR_MANIFEST, "SHA256SUMS does not list " + jarName, null);
                }
                Path file = emptyFile(tempDir.resolve(jarName));
                downloadToFile(entry.getValue(), file);
                verifiedHashes.put(jarName, verifiedDigest(file, expected));
                downloaded.put(jarName, file);
            }
            stage(latest, downloaded, verifiedHashes, sumsText, actor);
            LOG.info("staged Veridger update {} requested by {}", target, actor.value());
            return new ApplyResult(true, "updates.flash.queued", target);
        } catch (ApplyFailure failure) {
            LOG.warn("update of {} aborted: {}", latest.tagName(), failure.getMessage(), failure.getCause());
            return new ApplyResult(false, failure.key, target);
        } finally {
            cleanupTempDir(tempDir);
        }
    }

    /**
     * A failure of one step of applying an update, with the message key that the page shows for it. Each step throws it with
     * the key of its own kind, so that a failed download, a failed write on the disk, an invalid manifest and a checksum or
     * signature that does not match are told apart.
     */
    private static final class ApplyFailure extends Exception {

        @Serial
        private static final long serialVersionUID = 1L;

        private final String key;

        ApplyFailure(String key, String message, @Nullable Throwable cause) {
            super(message, cause);
            this.key = key;
        }
    }

    private Path verificationDirectory() throws ApplyFailure {
        try {
            return queue.createVerificationDirectory();
        } catch (IOException e) {
            throw new ApplyFailure(ERROR_STAGING, "the verification directory could not be created", e);
        }
    }

    /**
     * Creates the empty file that a jar is downloaded into, so that a file that cannot be made on the disk is a failure of
     * the disk and not of the download.
     */
    private static Path emptyFile(Path file) throws ApplyFailure {
        try {
            return Files.createFile(file);
        } catch (IOException e) {
            throw new ApplyFailure(ERROR_STAGING, "the file for " + file.getFileName() + " could not be created", e);
        }
    }

    private void stage(ReleaseInfo latest, Map<String, Path> downloaded, Map<String, String> verifiedHashes,
            String sumsText, OwnerIdentity actor) throws ApplyFailure {
        try {
            queue.stageAndRequest(latest, downloaded, verifiedHashes, sumsText, actor.value(), clock.instant());
        } catch (IOException e) {
            throw new ApplyFailure(ERROR_STAGING, "the verified update could not be staged", e);
        }
    }

    /**
     * Downloads {@code SHA256SUMS} and its signature, verifies the signature with the release key and that the manifest
     * names this release, and returns its text. Nothing of the manifest is read before the signature passed.
     */
    private String verifiedManifest(ReleaseInfo latest, ReleaseAsset sumsAsset, ReleaseAsset signatureAsset)
            throws ApplyFailure {
        byte[] sumsBytes = downloadBytes(sumsAsset, MAX_SUMS_BYTES);
        byte[] signature = downloadBytes(signatureAsset, MAX_SIGNATURE_BYTES);
        try {
            verifier.verifyManifestSignature(sumsBytes, signature);
        } catch (IOException | IllegalArgumentException e) {
            throw new ApplyFailure(ERROR_SIGNATURE, "the signature of " + SHA256SUMS + " is not valid for the release key", e);
        }
        String sumsText = StandardCharsets.UTF_8.decode(ByteBuffer.wrap(sumsBytes)).toString();
        try {
            verifier.verifyManifestRelease(sumsText, latest.tagName());
        } catch (IOException e) {
            throw new ApplyFailure(ERROR_SIGNATURE, "the signed " + SHA256SUMS + " is not the one of this release", e);
        }
        return sumsText;
    }

    /**
     * The refusal of a release whose signed manifest does not say which schema it needs, or that needs a newer schema than
     * the installed one on a host that is not set up for schema updates; none otherwise.
     */
    private @Nullable ApplyResult refusedBySchema(String signedManifest, String target) {
        int required;
        try {
            required = verifier.requiredSchema(signedManifest);
        } catch (IOException e) {
            LOG.warn("update of {} aborted: the signed manifest names no schema version", target, e);
            return new ApplyResult(false, ERROR_SCHEMA_UNKNOWN, target);
        }
        if (required > schema.current() && !canMigrateSchema()) {
            LOG.warn("update of {} aborted: it needs schema V{} and the installed schema is V{}", target, required,
                    schema.current());
            return new ApplyResult(false, ERROR_SCHEMA_REQUIRED, target);
        }
        return null;
    }

    private Map<String, String> parsedManifest(String signedManifest) throws ApplyFailure {
        try {
            return verifier.parseManifest(signedManifest);
        } catch (IllegalArgumentException e) {
            throw new ApplyFailure(ERROR_MANIFEST, "the signed " + SHA256SUMS + " has a malformed line", e);
        }
    }

    private String verifiedDigest(Path file, String expected) throws ApplyFailure {
        try {
            return verifier.verify(file, expected);
        } catch (ChecksumMismatchException e) {
            throw new ApplyFailure(ERROR_CHECKSUM, "a downloaded jar does not match the signed " + SHA256SUMS, e);
        } catch (IOException e) {
            throw new ApplyFailure(ERROR_STAGING, "a downloaded jar could not be read back", e);
        }
    }

    private byte[] downloadBytes(ReleaseAsset asset, long maxBytes) throws ApplyFailure {
        try {
            return releases.downloadBytes(asset.downloadUrl(), maxBytes);
        } catch (IOException e) {
            throw new ApplyFailure(ERROR_DOWNLOAD, "could not download " + asset.name(), e);
        }
    }

    private void downloadToFile(ReleaseAsset asset, Path file) throws ApplyFailure {
        try {
            releases.downloadToFile(asset.downloadUrl(), file, MAX_JAR_BYTES);
        } catch (GitHubReleaseClient.TargetWriteException e) {
            throw new ApplyFailure(ERROR_STAGING, "could not write " + asset.name() + " to disk", e);
        } catch (IOException e) {
            throw new ApplyFailure(ERROR_DOWNLOAD, "could not download " + asset.name(), e);
        }
    }

    /**
     * The release by its version: not newer, a major upgrade (which only the installer does), or an update. Whether it needs
     * a newer schema is in its signed manifest, which {@link #refusedBySchema} reads once the signature is verified.
     */
    private static Availability classify(SemVer current, ReleaseInfo latest) {
        if (!latest.version().isNewerThan(current)) {
            return Availability.UP_TO_DATE;
        }
        if (latest.version().isMajorUpgradeFrom(current)) {
            return Availability.SCHEMA_MIGRATION_REQUIRED;
        }
        return Availability.UPDATE_AVAILABLE;
    }

    private boolean canMigrateSchema() {
        Path marker = config.schemaMigrationMarker();
        return marker != null && Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS);
    }

    private static void cleanupTempDir(@Nullable Path dir) {
        if (dir == null || !Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        for (String name : SERVER_JARS) {
            try {
                Files.deleteIfExists(dir.resolve(name));
            } catch (IOException notDeleted) {
                LOG.debug("could not delete temp jar {}", name, notDeleted);
            }
        }
        try {
            Files.deleteIfExists(dir);
        } catch (IOException notDeleted) {
            LOG.debug("could not delete temp update directory", notDeleted);
        }
    }
}
