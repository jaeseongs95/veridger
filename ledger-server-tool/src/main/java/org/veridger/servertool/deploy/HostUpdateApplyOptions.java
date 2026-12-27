// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.release.ReleaseDownloader;
import org.veridger.release.RepositorySlug;

/**
 * Validated options for {@code host-update apply}.
 *
 * @param name instance name (used for service names {@code <name>} and {@code <name>-admin})
 * @param lib installation directory containing the server JARs, lock file, installed version marker, and backups
 * @param etc settings directory whose {@code update/} child holds {@code request.properties}, {@code staged/}, and
 *     {@code status.properties}
 * @param mcpPort loopback HTTP port serving {@code /healthz} for the MCP server service
 * @param adminPort loopback HTTP port serving {@code /healthz} for the admin web service
 * @param repository pinned GitHub repository ({@code owner/repo}) from which authoritative checksums and signatures are
 *     downloaded over HTTPS
 * @param healthCeiling upper bound on waiting for a running service whose {@code /healthz} never returns {@code UP}
 * @param javaExecutable optional pinned Java executable path verified not to be a link or reparse point when supplied
 */
public record HostUpdateApplyOptions(
        String name,
        Path lib,
        Path etc,
        int mcpPort,
        int adminPort,
        String repository,
        Duration healthCeiling,
        @Nullable Path javaExecutable) {

    /** Option name for the instance name. */
    public static final String OPTION_NAME = "name";
    /** Option name for the installation library directory. */
    public static final String OPTION_LIB = "lib";
    /** Option name for the host settings directory. */
    public static final String OPTION_ETC = "etc";
    /** Option name for the MCP server loopback port. */
    public static final String OPTION_MCP_PORT = "mcp-port";
    /** Option name for the admin web loopback port. */
    public static final String OPTION_ADMIN_PORT = "admin-port";
    /** Option name for the pinned {@code owner/repo} release repository. */
    public static final String OPTION_REPO = "repo";
    /** Option name for the health wait safety ceiling in seconds. */
    public static final String OPTION_HEALTH_CEILING = "health-ceiling";
    /** Option name for the optional pinned Java executable path. */
    public static final String OPTION_JAVA = "java";

    /** Default health wait safety ceiling matching the Linux updater unit budget. */
    public static final Duration DEFAULT_HEALTH_CEILING = Duration.ofSeconds(600);
    /** Longest accepted health wait: the whole seconds of an int, as the settings of the admin console take them. */
    public static final Duration MAX_HEALTH_CEILING = Duration.ofSeconds(Integer.MAX_VALUE);
    /** Maximum accepted size for {@code request.properties}. */
    public static final long MAX_REQUEST_BYTES = 64L * 1024L;
    /** Maximum accepted size for authoritative {@code SHA256SUMS}. */
    public static final long MAX_MANIFEST_BYTES = 1024L * 1024L;
    /** Maximum accepted size for authoritative {@code SHA256SUMS.sig}. */
    public static final long MAX_SIGNATURE_BYTES = 16_384L;
    /** Maximum accepted size for each staged server JAR. */
    public static final long MAX_JAR_BYTES = ReleaseDownloader.MAX_SERVER_JAR_BYTES;
    /** Maximum accepted size for the host updater script of a release. */
    public static final long MAX_SCRIPT_BYTES = 1024L * 1024L;

    /** Server JARs replaced atomically as one release set. */
    public static final List<String> SERVER_JARS = List.of(
            DeployLayout.CLI_JAR, DeployLayout.MCP_JAR, DeployLayout.ADMIN_JAR, DeployLayout.SERVER_TOOL_JAR);

    private static final Pattern INSTANCE_PATTERN = Pattern.compile(DeployForms.NAME);
    private static final int MIN_PORT = 1;
    private static final int MAX_PORT = 65_535;

    public HostUpdateApplyOptions {
        Objects.requireNonNull(name, "name");
        if (!INSTANCE_PATTERN.matcher(name).matches() || name.endsWith("-admin")) {
            throw new IllegalArgumentException("invalid instance name");
        }
        Objects.requireNonNull(lib, "lib");
        Objects.requireNonNull(etc, "etc");
        requirePort(mcpPort, "mcpPort");
        requirePort(adminPort, "adminPort");
        Objects.requireNonNull(repository, "repository");
        if (!RepositorySlug.isValid(repository)) {
            throw new IllegalArgumentException("invalid repository");
        }
        Objects.requireNonNull(healthCeiling, "healthCeiling");
        if (!healthCeiling.isPositive() || healthCeiling.compareTo(MAX_HEALTH_CEILING) > 0) {
            throw new IllegalArgumentException("healthCeiling must be between 1 and " + MAX_HEALTH_CEILING.toSeconds()
                    + " seconds");
        }
    }

    /** Name of the MCP server service for this instance. */
    public String mcpServiceName() {
        return name;
    }

    /** Name of the admin web service for this instance. */
    public String adminServiceName() {
        return name + "-admin";
    }

    private static void requirePort(int port, String label) {
        if (port < MIN_PORT || port > MAX_PORT) {
            throw new IllegalArgumentException(label + " must be between " + MIN_PORT + " and " + MAX_PORT);
        }
    }
}
