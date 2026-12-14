// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import java.io.IOException;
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
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.info.BuildProperties;
import org.springframework.stereotype.Service;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Orchestrates Veridger release checks, schema-compatibility gating, verification of the release signature of
 * {@code SHA256SUMS} and of the SHA-256 digest of every artifact, and staging of least-privilege OS update requests.
 */
@Service
public final class UpdateService implements DisposableBean {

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

    /** Complete view model rendered on {@code /updates}. */
    public record UpdateView(String currentVersion, int currentSchemaVersion, String repository,
            Availability availability, String latestVersion, String releaseUrl, int requiredSchemaVersion,
            boolean canApply, UpdateStatus queueStatus, String stagingErrorKey) {

        public UpdateView(String currentVersion, int currentSchemaVersion, String repository,
                Availability availability, String latestVersion, String releaseUrl, int requiredSchemaVersion,
                boolean canApply, UpdateStatus queueStatus) {
            this(currentVersion, currentSchemaVersion, repository, availability, latestVersion, releaseUrl,
                    requiredSchemaVersion, canApply, queueStatus, "");
        }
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
    private final boolean ownsExecutor;
    private final ReentrantLock applyLock = new ReentrantLock();
    private final Object stagingLock = new Object();
    private final AtomicReference<CachedRelease> latestCache = new AtomicReference<>();
    private final AtomicReference<StagingState> stagingState = new AtomicReference<>();

    public UpdateService(LedgerAdminProperties properties, SchemaVersionSource schema, ReleaseClient releases,
            ChecksumVerifier verifier, UpdateQueue queue, Clock clock) {
        this(properties, schema, releases, verifier, queue, clock, properties.update().currentVersion(),
                Runnable::run, false);
    }

    public UpdateService(LedgerAdminProperties properties, SchemaVersionSource schema, ReleaseClient releases,
            ChecksumVerifier verifier, UpdateQueue queue, Clock clock, Executor backgroundExecutor) {
        this(properties, schema, releases, verifier, queue, clock, properties.update().currentVersion(),
                backgroundExecutor, false);
    }

    @Autowired
    public UpdateService(LedgerAdminProperties properties, SchemaVersionSource schema, ReleaseClient releases,
            ChecksumVerifier verifier, UpdateQueue queue, Clock clock, BuildProperties build) {
        this(properties, schema, releases, verifier, queue, clock, build.getVersion(),
                newBackgroundExecutor(), true);
    }

    private UpdateService(LedgerAdminProperties properties, SchemaVersionSource schema, ReleaseClient releases,
            ChecksumVerifier verifier, UpdateQueue queue, Clock clock, String currentVersion,
            Executor backgroundExecutor, boolean ownsExecutor) {
        this.config = properties.update();
        this.currentVersion = currentVersion;
        this.schema = schema;
        this.releases = releases;
        this.verifier = verifier;
        this.queue = queue;
        this.clock = clock;
        this.backgroundExecutor = backgroundExecutor;
        this.ownsExecutor = ownsExecutor;
    }

    private static ExecutorService newBackgroundExecutor() {
        return Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "veridger-update-staging");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    public void destroy() {
        if (ownsExecutor && backgroundExecutor instanceof ExecutorService service) {
            service.shutdownNow();
        }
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
                    Availability.DISABLED, "", "", currentSchema, false, status, effective.errorKey());
        }
        SemVer current = SemVer.parse(currentVersion).orElse(new SemVer(0, 0, 0));
        ReleaseInfo latest;
        try {
            latest = latestCached();
        } catch (IOException e) {
            LOG.warn("could not check latest Veridger release for {}", config.repository(), e);
            return new UpdateView(currentVersion, currentSchema, config.repository(),
                    Availability.CHECK_FAILED, "", "", currentSchema, false, status, effective.errorKey());
        }
        Availability availability = classify(current, latest, currentSchema);
        boolean canApply = availability == Availability.UPDATE_AVAILABLE
                && status.state() != UpdateStatus.State.STAGING
                && status.state() != UpdateStatus.State.PENDING
                && status.state() != UpdateStatus.State.RECOVERY_REQUIRED;
        return new UpdateView(currentVersion, currentSchema, config.repository(),
                availability, latest.version().text(), latest.htmlUrl(), latest.requiredSchemaVersion(),
                canApply, status, effective.errorKey());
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
            UpdateStatus fileStatus = queue.readStatus();
            if (fileStatus.state() == UpdateStatus.State.PENDING) {
                return new ApplyResult(false, "updates.error.alreadyPending", fileStatus.targetVersion());
            }
            if (fileStatus.state() == UpdateStatus.State.RECOVERY_REQUIRED) {
                return new ApplyResult(false, "updates.queue.RECOVERY_REQUIRED", fileStatus.targetVersion());
            }
            SemVer currentVer = SemVer.parse(currentVersion).orElse(new SemVer(0, 0, 0));
            ReleaseInfo latest;
            try {
                latest = latestCached();
            } catch (IOException e) {
                LOG.warn("update aborted before staging: could not check latest release", e);
                return new ApplyResult(false, "updates.error.checkFailed", "");
            }
            Availability availability = classify(currentVer, latest, schema.current());
            if (availability == Availability.UP_TO_DATE) {
                return new ApplyResult(false, "updates.error.upToDate", latest.version().text());
            }
            if (availability == Availability.SCHEMA_MIGRATION_REQUIRED) {
                return new ApplyResult(false, "updates.error.schemaRequired", latest.version().text());
            }
            target = latest.version().text();
            stagingState.set(new StagingState(true, target, clock.instant(), ""));
        }
        try {
            backgroundExecutor.execute(() -> runBackgroundApply(actor));
        } catch (RejectedExecutionException rejected) {
            LOG.warn("update staging executor rejected background task", rejected);
            stagingState.set(new StagingState(false, target, clock.instant(), "updates.error.checkFailed"));
            return new ApplyResult(false, "updates.error.checkFailed", target);
        }
        return new ApplyResult(true, "updates.flash.started", target);
    }

    private void runBackgroundApply(OwnerIdentity actor) {
        try {
            ApplyResult result = applyLatest(actor);
            if (result.accepted()) {
                stagingState.set(null);
            } else {
                stagingState.set(new StagingState(false, result.targetVersion(), clock.instant(), result.flashKey()));
            }
        } catch (RuntimeException unexpected) {
            LOG.warn("unexpected error while staging Veridger update", unexpected);
            stagingState.set(new StagingState(false, "", clock.instant(), "updates.error.checksumFailed"));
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
                && !isFileStatusNewer(fileStatus, st.updatedAt())) {
            return new EffectiveQueue(
                    new UpdateStatus(UpdateStatus.State.FAILED, st.targetVersion(), st.updatedAt().toString(), ""),
                    st.errorKey());
        }
        return new EffectiveQueue(fileStatus, "");
    }

    private static boolean isFileStatusNewer(UpdateStatus fileStatus, Instant stagingUpdatedAt) {
        if (fileStatus.updatedAt() == null || fileStatus.updatedAt().isBlank()) {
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
     * Re-fetches the latest release, verifies schema compatibility and every SHA-256 digest against {@code SHA256SUMS},
     * and atomically stages the update request for the host updater.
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
        UpdateStatus status = queue.readStatus();
        if (status.state() == UpdateStatus.State.PENDING) {
            return new ApplyResult(false, "updates.error.alreadyPending", status.targetVersion());
        }
        if (status.state() == UpdateStatus.State.RECOVERY_REQUIRED) {
            return new ApplyResult(false, "updates.queue.RECOVERY_REQUIRED", status.targetVersion());
        }
        SemVer current = SemVer.parse(currentVersion).orElse(new SemVer(0, 0, 0));
        ReleaseInfo latest;
        try {
            latest = releases.fetchLatest();
            latestCache.set(new CachedRelease(latest, clock.instant().plus(INSPECT_CACHE_TTL)));
        } catch (IOException e) {
            LOG.warn("update aborted: could not fetch latest release", e);
            return new ApplyResult(false, "updates.error.checkFailed", "");
        }
        Availability availability = classify(current, latest, schema.current());
        if (availability == Availability.UP_TO_DATE) {
            return new ApplyResult(false, "updates.error.upToDate", latest.version().text());
        }
        if (availability == Availability.SCHEMA_MIGRATION_REQUIRED) {
            return new ApplyResult(false, "updates.error.schemaRequired", latest.version().text());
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
            return new ApplyResult(false, "updates.error.signatureFailed", latest.version().text());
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

        Path tempDir = null;
        try {
            byte[] sumsBytes = releases.downloadBytes(sumsAsset.downloadUrl(), MAX_SUMS_BYTES);
            String sumsText = StandardCharsets.UTF_8.decode(ByteBuffer.wrap(sumsBytes)).toString();
            if (!signatureIsValid(sumsBytes, signatureAsset) || !namesRelease(sumsText, latest.tagName())) {
                LOG.warn("update aborted: the signature of {} of release {} is not valid for it", SHA256SUMS, latest.tagName());
                return new ApplyResult(false, "updates.error.signatureFailed", latest.version().text());
            }
            Map<String, String> expectedHashes = verifier.parseManifest(sumsText);

            tempDir = queue.createVerificationDirectory();
            Map<String, Path> downloaded = new LinkedHashMap<>();
            Map<String, String> verifiedHashes = new LinkedHashMap<>();
            for (Map.Entry<String, ReleaseAsset> entry : jarAssets.entrySet()) {
                String jarName = entry.getKey();
                String expected = expectedHashes.get(jarName);
                if (expected == null) {
                    LOG.warn("update aborted: SHA256SUMS does not list {}", jarName);
                    return new ApplyResult(false, "updates.error.checksumFailed", latest.version().text());
                }
                Path file = tempDir.resolve(jarName);
                releases.downloadToFile(entry.getValue().downloadUrl(), file, MAX_JAR_BYTES);
                String verified = verifier.verify(file, expected);
                downloaded.put(jarName, file);
                verifiedHashes.put(jarName, verified);
            }
            queue.stageAndRequest(latest, downloaded, verifiedHashes, sumsText, actor.value(), clock.instant());
            LOG.info("staged Veridger update {} requested by {}", latest.version().text(), actor.value());
            return new ApplyResult(true, "updates.flash.queued", latest.version().text());
        } catch (IllegalArgumentException | IOException e) {
            LOG.warn("update verification or staging failed for {}", latest.tagName(), e);
            return new ApplyResult(false, "updates.error.checksumFailed", latest.version().text());
        } finally {
            cleanupTempDir(tempDir);
        }
    }

    /** Whether the signature asset is a signature of the manifest made with the release key; a failed download is a failure. */
    private boolean signatureIsValid(byte[] sumsBytes, ReleaseAsset signatureAsset) {
        try {
            byte[] signature = releases.downloadBytes(signatureAsset.downloadUrl(), MAX_SIGNATURE_BYTES);
            verifier.verifyManifestSignature(sumsBytes, signature);
            return true;
        } catch (IOException | IllegalArgumentException e) {
            LOG.warn("the release signature could not be verified", e);
            return false;
        }
    }

    /** Whether the signed manifest is the one of this release and not of another that was signed too (no rollback). */
    private boolean namesRelease(String sumsText, String tagName) {
        try {
            verifier.verifyManifestRelease(sumsText, tagName);
            return true;
        } catch (IOException e) {
            LOG.warn("the signed SHA256SUMS is not the one of release {}", tagName, e);
            return false;
        }
    }

    private Availability classify(SemVer current, ReleaseInfo latest, int currentSchema) {
        if (!latest.version().isNewerThan(current)) {
            return Availability.UP_TO_DATE;
        }
        if (latest.version().isMajorUpgradeFrom(current)
                || (latest.requiredSchemaVersion() > currentSchema && !canMigrateSchema())) {
            return Availability.SCHEMA_MIGRATION_REQUIRED;
        }
        return Availability.UPDATE_AVAILABLE;
    }

    private boolean canMigrateSchema() {
        Path marker = config.schemaMigrationMarker();
        return marker != null && Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS);
    }

    private static void cleanupTempDir(Path dir) {
        if (dir == null || !Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        for (String name : SERVER_JARS) {
            try {
                Files.deleteIfExists(dir.resolve(name));
            } catch (IOException ignored) {
                LOG.debug("could not delete temp jar {}", name, ignored);
            }
        }
        try {
            Files.deleteIfExists(dir);
        } catch (IOException ignored) {
            LOG.debug("could not delete temp update directory", ignored);
        }
    }
}
