// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.install;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.commandline.CliException;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.FailureException;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.deploy.AotStart;
import org.veridger.servertool.deploy.AttachmentKeyRelocation;
import org.veridger.servertool.deploy.DeployLayout;
import org.veridger.servertool.deploy.UpdateMigrationCatalog;

/**
 * Coordinates the complete server installation transaction:
 *
 * <ol>
 *   <li>Verify host tools and run {@code render-deploy --check} before mutating anything.</li>
 *   <li>Record running services and stop them.</li>
 *   <li>Capture a backup snapshot of pre-existing binaries, configs, units, and updater metadata.</li>
 *   <li>Verify staged JARs, driver, WinSW (Windows), and optional updater script.</li>
 *   <li>Ensure OS service account (POSIX) and execute {@code prepare-host}.</li>
 *   <li>Provision secrets, generate tokens (printing new tokens once), register driver, optionally initialize
 *       attachment key (Linux) and automatic schema-update credentials.</li>
 *   <li>Run {@code setup}.</li>
 *   <li>Register host updater (when present) and write updater metadata ({@code .installed-version},
 *       {@code .updater-java}, {@code .schema-updates}).</li>
 *   <li>Register and start services, then verify loopback {@code /healthz} endpoints.</li>
 * </ol>
 *
 * <p>On a failure or interruption from the stop of the services on, the services that ran before, backed-up files, and
 * prior updater state are restored while preserving the original root failure (rollback errors are attached as suppressed).
 * When the setup of a program that adds schema files ({@link UpdateMigrationCatalog#addsMigrations}) has begun, nothing is put
 * back: the previous servers refuse a schema that was raised or whose migration failed. The new program stays, its services are
 * stopped, and the operator is told to install again or to restore the backup.
 * A stop that fails stops the installation: no file is replaced below a service that still runs.
 */
final class InstallWorkflow {

    @FunctionalInterface
    interface BackupFactory {
        InstallBackup capture(InstallPlan plan) throws IOException;
    }

    @FunctionalInterface
    interface VersionReader {
        String read(Path cliJar) throws IOException;
    }

    private final InstallPlatform platform;
    private final InstallStepRunner steps;
    private final CliOutput output;
    private final BackupFactory backupFactory;
    private final VersionReader versionReader;
    private final AttachmentKeyRelocation keyRelocation;

    InstallWorkflow(InstallPlatform platform, InstallStepRunner steps, CliOutput output,
            BackupFactory backupFactory, VersionReader versionReader, AttachmentKeyRelocation keyRelocation) {
        this.platform = Objects.requireNonNull(platform, "platform");
        this.steps = Objects.requireNonNull(steps, "steps");
        this.output = Objects.requireNonNull(output, "output");
        this.backupFactory = Objects.requireNonNull(backupFactory, "backupFactory");
        this.versionReader = Objects.requireNonNull(versionReader, "versionReader");
        this.keyRelocation = Objects.requireNonNull(keyRelocation, "keyRelocation");
    }

    void execute(InstallPlan plan) {
        Objects.requireNonNull(plan, "plan");
        Set<String> previouslyRunning;
        try {
            tellHowToSeparateAccounts(plan);
            platform.verifyToolsAvailable(plan);
            // before the services stop: a file that is missing or of another version costs no downtime
            verifyStagedInputs(plan);
            timed("checked the files and the settings", () -> steps.renderDeployCheck(plan));
            previouslyRunning = platform.queryRunningServices(plan);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new FailureException(ServerErrorCode.HOST_UPDATE_INTERRUPTED, interrupted);
        } catch (IOException failure) {
            throw new FailureException(ServerErrorCode.HOST_UPDATE_FAILED, failure, describe(failure));
        }

        boolean schemaChanging = false;
        boolean updaterRegistered = false;
        boolean servicesStarted = false;
        InstallBackup backup = null;
        AttachmentKeyRelocation.Moved keys = null;
        AttachmentKeyRelocation.Reversal accounts = null;
        boolean installed = false;
        try {
            // before the stop: a restart that is due would start a service again while its files change
            timed("stopped the services", () -> {
                platform.holdServices(plan);
                platform.stopServices(plan);
            });
            steps.requireFreePorts(plan);
            long saving = System.nanoTime();
            backup = backupFactory.capture(plan);
            // asked while the previous JARs are still in place
            boolean addsMigrations = UpdateMigrationCatalog.addsMigrations(plan.lib(), plan.jars());
            took("saved the installed files", saving);
            // before the settings name the new folder of the keys; a failed run moves them back with the old settings
            keys = relocateKeys(plan);
            long preparing = System.nanoTime();
            accounts = platform.ensureServiceUser(plan);
            String warned = steps.prepareHost(plan);
            if (!warned.isBlank()) {
                output.warn(warned.stripTrailing());
            }
            took("copied the programs and set who may read and change them", preparing);

            timed("stored the database password", () -> steps.secretSetJdbcPassword(plan));
            timed("made the access tokens", () -> {
                emitIfPresent(steps.tokenGenerateAdmin(plan));
                emitIfPresent(steps.tokenGenerateMcp(plan));
            });
            timed("registered the JDBC driver", () -> emitIfPresent(steps.driverRegister(plan)));
            if (platform.initializesAttachmentKeyAsInstaller()) {
                timed("made the key of the attachments", () -> steps.initAttachmentKey(plan));
            }
            if (plan.automaticSchemaUpdates()) {
                timed("prepared the automatic schema updates", () -> steps.hostUpdateProvision(plan));
            }
            schemaChanging = addsMigrations;
            timed("set up the database", () -> steps.setup(plan, plan.automaticSchemaUpdates()));

            Path updaterSource = plan.updaterSource();
            if (updaterSource != null) {
                String installedVersion = versionReader.read(plan.installedCliJar());
                platform.installUpdater(plan, updaterSource);
                updaterRegistered = true;
                platform.writeUpdaterMetadata(plan, installedVersion);
                if (plan.automaticSchemaUpdates()) {
                    platform.writeSchemaUpdatesMarker(plan);
                }
            } else if (plan.platformKind() == InstallPlatform.Kind.WINDOWS) {
                platform.writeUpdaterMetadata(plan, versionReader.read(plan.installedCliJar()));
            }

            servicesStarted = true;
            timed("started the services", () -> platform.registerAndStartServices(plan));
            timed("waited for both servers to answer", () -> requireHealthy(plan));
            // the registration has given the services their start type
            installed = true;
            endHold(plan);
            long caching = System.nanoTime();
            makeAotCaches(plan);
            took("made the caches for a faster start", caching);
            output.info("install: done. Check the MCP server with: " + platform.mcpCheckHint(plan));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            recover(plan, backup, keys, accounts, schemaChanging, updaterRegistered, servicesStarted, previouslyRunning, interrupted);
            throw new FailureException(ServerErrorCode.HOST_UPDATE_INTERRUPTED, interrupted);
        } catch (CliException failure) {
            recover(plan, backup, keys, accounts, schemaChanging, updaterRegistered, servicesStarted, previouslyRunning, failure);
            throw failure;
        } catch (IOException | RuntimeException failure) {
            recover(plan, backup, keys, accounts, schemaChanging, updaterRegistered, servicesStarted, previouslyRunning, failure);
            throw new FailureException(ServerErrorCode.HOST_UPDATE_FAILED, failure, describe(failure));
        } finally {
            if (!installed) {
                releaseServices(plan);
            }
            if (backup != null) {
                try {
                    backup.close();
                } catch (IOException cleanupFailure) {
                    output.warn("install: failed to remove temporary backup directory: "
                            + cleanupFailure.getClass().getSimpleName());
                }
            }
        }
    }

    /** A step of an installation. */
    @FunctionalInterface
    private interface Step {
        void run() throws IOException, InterruptedException;
    }

    private void timed(String done, Step step) throws IOException, InterruptedException {
        long started = System.nanoTime();
        step.run();
        took(done, started);
    }

    /** Says what is done and how long it took, so that a slow host shows where its time goes. */
    private void took(String done, long started) {
        output.info(String.format(Locale.ROOT, "install: %s (%.1f s)", done, (System.nanoTime() - started) / 1e9));
    }

    private void releaseServices(InstallPlan plan) {
        // an interrupted run puts the start types back too: the tools do not run while the thread is interrupted
        boolean interrupted = Thread.interrupted();
        try {
            platform.releaseServices(plan);
        } catch (IOException notReleased) {
            output.warn("install: a service may be left disabled: " + describe(notReleased)
                    + ". Run the installer again with the same options.");
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** The installation runs by now: what cannot be tidied up is said and does not take it back. */
    private void endHold(InstallPlan plan) {
        try {
            platform.endHold(plan);
        } catch (IOException notEnded) {
            output.warn("install: the record of the start types of the services was not removed: " + describe(notEnded)
                    + ". Run the installer again before you disable a service.");
        }
    }

    private void requireHealthy(InstallPlan plan) throws InterruptedException {
        try {
            steps.verifyHealth(plan, platform.keptOffServices(plan));
        } catch (IOException unhealthy) {
            throw new FailureException(ServerErrorCode.INSTALL_SERVICES_UNHEALTHY, unhealthy, describe(unhealthy),
                    serviceLogs(plan));
        }
    }

    /** Where to read why a service does not answer. */
    private static String serviceLogs(InstallPlan plan) {
        if (plan.platformKind() == InstallPlatform.Kind.LINUX) {
            return "journalctl -u " + plan.mcpServiceName() + " -u " + plan.adminServiceName();
        }
        return InstallFiles.hostPath(plan.platformKind(), plan.root(), Objects.requireNonNull(plan.layout().logs())).toString();
    }

    /**
     * Makes the AOT caches that the next start of each program uses, once the installation runs. Nothing here fails it or takes
     * it back: without a cache a program starts from its JAR.
     */
    private void makeAotCaches(InstallPlan plan) {
        output.info("install: the services run. Making the AOT caches for their next start.");
        try {
            List<String> missing = steps.buildAotCaches(plan);
            if (!missing.isEmpty()) {
                output.warn("install: no AOT cache for " + String.join(", ", missing)
                        + "; the start is slower without it. Run the installer again to retry.");
            }
            steps.removeUnusedAotCaches(plan);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            output.warn("install: interrupted while making the AOT caches. Run the installer again to make them.");
        } catch (IOException | RuntimeException failure) {
            output.warn("install: the AOT caches were not completed: " + describe(failure));
        }
    }

    /** One line for a Windows installation that keeps running both services as one account. */
    private void tellHowToSeparateAccounts(InstallPlan plan) throws IOException {
        if (plan.platformKind() != InstallPlatform.Kind.WINDOWS || plan.options().serviceAccount() != null) {
            return;
        }
        Optional<String> installed = DeployLayout.installedWindowsAccount(plan.etc());
        if (installed.isEmpty() || installed.orElseThrow().equals(DeployLayout.NEW_INSTALLATION_WINDOWS_ACCOUNT)) {
            return;
        }
        if (plan.layout().usesVirtualAccounts()) {
            output.info("install: an earlier change to an account for each service did not finish; this run finishes it.");
        } else {
            output.info("install: both services keep running as " + installed.orElseThrow() + ". To give each service an "
                    + "account of its own, run the installer again with --service-account="
                    + DeployLayout.NEW_INSTALLATION_WINDOWS_ACCOUNT + ".");
        }
    }

    private void verifyStagedInputs(InstallPlan plan) throws IOException {
        for (String jar : List.of(DeployLayout.CLI_JAR, DeployLayout.MCP_JAR, DeployLayout.ADMIN_JAR)) {
            Path staged = plan.jars().resolve(jar);
            if (!InstallFiles.isPlainRegularFile(staged)) {
                throw new IOException("required release JAR is missing or not a regular file: " + staged);
            }
        }
        if (!InstallFiles.isPlainRegularFile(plan.driverJar())) {
            throw new IOException("JDBC driver JAR is missing or not a regular file: " + plan.driverJar());
        }
        if (plan.winsw() != null && !InstallFiles.isPlainRegularFile(plan.winsw())) {
            throw new IOException("WinSW executable is missing or not a regular file: " + plan.winsw());
        }
        if (plan.updaterSource() != null && !InstallFiles.isPlainRegularFile(plan.updaterSource())) {
            throw new IOException("host updater script is missing or not a regular file: " + plan.updaterSource());
        }
        if (plan.automaticSchemaUpdates() && plan.updaterSource() == null) {
            throw new IOException("host updater script is required for automatic schema updates");
        }
        String requested = plan.options().version();
        if (requested != null && !InstallOptions.LATEST.equals(requested)) {
            String staged = "v" + versionReader.read(plan.stagedCliJar());
            if (!Objects.equals(staged, requested)) {
                throw new IOException("the release JARs are of " + staged + ", not of the requested version " + requested);
            }
        }
    }

    private AttachmentKeyRelocation.@Nullable Moved relocateKeys(InstallPlan plan) throws IOException {
        Path target = InstallFiles.hostPath(plan.platformKind(), plan.root(), plan.layout().attachmentKeyDirectory());
        AttachmentKeyRelocation.Moved moved = keyRelocation.relocate(plan.etc(), target).orElse(null);
        if (moved != null) {
            output.info("install: moved the attachment keys from " + moved.from() + " to " + moved.to()
                    + "; back up the keys from the new folder.");
        }
        return moved;
    }

    private void recover(InstallPlan plan, @Nullable InstallBackup backup, AttachmentKeyRelocation.@Nullable Moved keys,
            AttachmentKeyRelocation.@Nullable Reversal accounts, boolean schemaChanging, boolean updaterRegistered,
            boolean servicesStarted, Set<String> previouslyRunning, Throwable primaryFailure) {
        if (servicesStarted) {
            // the new services may run from the files that are put back next, and Windows locks the jars they run from
            try {
                platform.holdServices(plan);
                platform.stopServices(plan);
            } catch (IOException | InterruptedException stopFailure) {
                if (stopFailure instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                primaryFailure.addSuppressed(stopFailure);
            }
        }
        if (schemaChanging) {
            output.warn("install: the database schema may have been raised, so the previous program is not put back: the new "
                    + "program stays and its services are stopped. Fix the cause and install again with the same options, or "
                    + "restore the backup of the database and the previous release.");
            return;
        }
        if (updaterRegistered && (backup == null || !backup.updaterExistedBefore())) {
            try {
                platform.removeUpdaterRegistration(plan);
            } catch (IOException | InterruptedException cleanup) {
                if (cleanup instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                primaryFailure.addSuppressed(cleanup);
            }
        }
        if (backup != null) {
            try {
                // while the JARs are put back, the programs start from the installed ones
                AotStart.reset(plan.lib());
            } catch (IOException notReset) {
                primaryFailure.addSuppressed(notReset);
            }
            backup.restore(primaryFailure);
        }
        if (keys != null) {
            try {
                keys.undo();
            } catch (IOException undoFailure) {
                primaryFailure.addSuppressed(undoFailure);
                output.warn("install: the attachment keys could not be moved back to " + keys.from() + "; they are in " + keys.to()
                        + ".");
            }
        }
        if (accounts != null) {
            // after the settings are back and before the services start: they start as they ran before
            try {
                accounts.run();
            } catch (IOException notRestored) {
                primaryFailure.addSuppressed(notRestored);
                output.warn("install: the accounts of the services could not be put back completely: "
                        + describe(notRestored) + ". Install again with the same options.");
            }
        }
        if (!previouslyRunning.isEmpty()) {
            try {
                platform.restoreServices(plan, previouslyRunning);
            } catch (IOException | InterruptedException restoreFailure) {
                if (restoreFailure instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                primaryFailure.addSuppressed(restoreFailure);
            }
        }
    }

    private void emitIfPresent(String text) {
        if (!text.isBlank()) {
            output.info(text.stripTrailing());
        }
    }

    private static String describe(Throwable failure) {
        String message = failure.getMessage();
        return message != null && !message.isBlank() ? message : failure.getClass().getSimpleName();
    }
}
