// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.install;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import org.veridger.files.FileKind;

/**
 * Target host platform capabilities selected by explicit {@code --platform} or file-system attribute capability
 * probing ({@link FileKind}), never by operating-system name strings.
 */
public interface InstallPlatform {

    /** Supported target platform families for server installations. */
    enum Kind {
        LINUX("linux", "veridger-updater.sh"),
        WINDOWS("windows", "veridger-updater.cmd");

        private final String optionValue;
        private final String updaterFileName;

        Kind(String optionValue, String updaterFileName) {
            this.optionValue = optionValue;
            this.updaterFileName = updaterFileName;
        }

        public String optionValue() {
            return optionValue;
        }

        public String updaterFileName() {
            return updaterFileName;
        }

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

    /** Platform family implemented by this adapter. */
    Kind kind();

    /** Whether this platform creates a dedicated OS service user and runs secret/DB steps under it. */
    boolean requiresServiceUser();

    /** Whether the initial attachment encryption key must be created while holding installer/root privileges. */
    boolean initializesAttachmentKeyAsInstaller();

    /** Returns the subset of {@code [mcpService, adminService]} currently running before installation mutates files. */
    java.util.Set<String> queryRunningServices(InstallPlan plan) throws IOException, InterruptedException;

    /**
     * Stops existing service instances before backing up and replacing binaries or configurations. A service that is not
     * installed or does not run needs no stop.
     *
     * @throws IOException when a service cannot be stopped, or its state cannot be read
     */
    void stopServices(InstallPlan plan) throws IOException, InterruptedException;

    /** Ensures the dedicated OS service account exists and can execute the configured Java runtime (when required). */
    void ensureServiceUser(InstallPlan plan) throws IOException, InterruptedException;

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

    /** Best-effort removal of newly created updater registration/units during rollback of a failed fresh install. */
    void removeUpdaterRegistration(InstallPlan plan) throws IOException, InterruptedException;

    /** Validates that platform-specific system commands required for this plan are available before mutation. */
    void verifyToolsAvailable(InstallPlan plan) throws IOException;

    /** Formats the exact operator command hint for running {@code mcp-check} after installation succeeds. */
    String mcpCheckHint(InstallPlan plan);
}
