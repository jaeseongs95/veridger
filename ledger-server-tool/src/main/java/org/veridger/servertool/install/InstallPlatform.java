// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.install;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Set;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.veridger.files.FileKind;
import org.veridger.servertool.deploy.AttachmentKeyRelocation;
import org.veridger.servertool.deploy.DeployLayout;

/**
 * Target host platform capabilities selected by explicit {@code --platform} or file-system attribute capability
 * probing ({@link FileKind}), never by operating-system name strings.
 */
public interface InstallPlatform {

    /** Supported target platform families for server installations. */
    @RequiredArgsConstructor
    @Getter
    enum Kind {
        LINUX("linux", DeployLayout.UPDATER_SH),
        WINDOWS("windows", DeployLayout.UPDATER_CMD);

        private final String optionValue;
        private final String updaterFileName;

        public static Kind parse(String raw) {
            for (Kind candidate : values()) {
                if (Objects.equals(candidate.optionValue, raw)) {
                    return candidate;
                }
            }
            throw new IllegalArgumentException("Unsupported platform: " + raw);
        }

        /**
         * Detects the default platform family strictly from the volume attribute views exposed at {@code probePath}.
         *
         * @throws IOException when the volume attributes cannot be inspected or expose neither POSIX nor ACL views
         */
        public static Kind detectFrom(Path probePath) throws IOException {
            FileKind kind = FileKind.of(probePath);
            return switch (kind) {
                case POSIX -> LINUX;
                case ACL -> WINDOWS;
                case OTHER -> throw new IOException(
                        "Cannot determine target platform: volume supports neither POSIX nor ACL attribute views");
            };
        }
    }

    /** Whether the initial attachment encryption key must be created while holding installer/root privileges. */
    boolean initializesAttachmentKeyAsInstaller();

    /** Returns the subset of {@code [mcpService, adminService]} currently running before installation mutates files. */
    java.util.Set<String> queryRunningServices(InstallPlan plan) throws IOException, InterruptedException;

    /**
     * Keeps the installed services from starting by themselves until {@link #releaseServices}, also by a restart that is
     * already due. On Linux a stop takes such a restart back, and nothing is done.
     */
    void holdServices(InstallPlan plan) throws IOException, InterruptedException;

    /** Gives the services that {@link #holdServices} held their start type again. */
    void releaseServices(InstallPlan plan) throws IOException;

    /** Ends what {@link #holdServices} began when {@link #registerAndStartServices} has given the services their start type. */
    void endHold(InstallPlan plan) throws IOException;

    /** The services that the operator had disabled: they are neither started nor waited for. */
    default Set<String> keptOffServices(InstallPlan plan) {
        return Set.of();
    }

    /**
     * Stops existing service instances before backing up and replacing binaries or configurations. A service that is not
     * installed or does not run needs no stop.
     *
     * @throws IOException when a service cannot be stopped, or its state cannot be read
     */
    void stopServices(InstallPlan plan) throws IOException, InterruptedException;

    /**
     * Ensures that the accounts of the services exist and can use the installation: on Linux the dedicated service user, which has
     * to be able to run the configured Java runtime; on Windows, for virtual accounts, the registration of the services (not
     * started), and for another account than the installed one the access of that account to the files that are there.
     *
     * @return puts the accounts, their access and the registrations back as this call found them, for a run that fails later
     */
    AttachmentKeyRelocation.Reversal ensureServiceUser(InstallPlan plan) throws IOException, InterruptedException;

    /** Installs the host updater script and registers its platform trigger (systemd path/service or scheduled task). */
    void installUpdater(InstallPlan plan, Path updaterSource) throws IOException, InterruptedException;

    /** Writes host updater metadata files ({@code .installed-version} and, on Windows, {@code .updater-java}). */
    void writeUpdaterMetadata(InstallPlan plan, String installedVersion) throws IOException;

    /** Writes the {@code .schema-updates} marker once automatic schema updates are provisioned and updater is installed. */
    void writeSchemaUpdatesMarker(InstallPlan plan) throws IOException;

    /** Enables and starts (or restarts) the MCP and Admin services. */
    void registerAndStartServices(InstallPlan plan) throws IOException, InterruptedException;

    /** Restores services that were running before a failed installation attempt. */
    void restoreServices(InstallPlan plan, java.util.Set<String> previouslyRunning)
            throws IOException, InterruptedException;

    /** Best-effort removal of newly created updater registration/units during rollback of a failed first installation. */
    void removeUpdaterRegistration(InstallPlan plan) throws IOException, InterruptedException;

    /** Validates that platform-specific system commands required for this plan are available before mutation. */
    void verifyToolsAvailable(InstallPlan plan) throws IOException;

    /** Formats the exact operator command hint for running {@code mcp-check} after installation succeeds. */
    String mcpCheckHint(InstallPlan plan);
}
