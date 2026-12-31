// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.install;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.servertool.deploy.DeployLayout;
import org.veridger.servertool.deploy.DeployOptions;

/**
 * Fully resolved and validated server installation plan built from {@link InstallOptions} before any host state is
 * changed.
 *
 * @param options validated raw options
 * @param platformKind target platform family
 * @param layout logical deployment layout (paths rendered into config files)
 * @param lib resolved host path for binaries, wrappers, and updater metadata
 * @param etc resolved host path for settings, driver directory, and secret folders
 * @param data resolved host path for installation data
 * @param logs resolved host path for service logs (Windows only, {@code null} on Linux)
 * @param unitDirectory resolved host path for systemd unit files (Linux only, {@code null} on Windows)
 * @param root optional test/staging root directory, or {@code null} for real host paths
 * @param java normalized Java executable path written into service configs and updater metadata
 * @param jars staged directory holding the release JARs
 * @param driverJar staged JDBC driver JAR file
 * @param driverFileName validated single-segment driver JAR filename
 * @param winsw validated WinSW executable path (Windows only, {@code null} on Linux)
 * @param pgDump optional absolute {@code pg_dump} executable path enabling automatic schema updates
 * @param updaterSource optional validated host updater script path
 * @param mcpPort resolved loopback port for the MCP server (1024..65535)
 * @param adminPort resolved loopback port for the Admin Web server (1024..65535, distinct from {@code mcpPort})
 * @param repo validated GitHub repository slug passed to the host updater
 */
public record InstallPlan(
        InstallOptions options,
        InstallPlatform.Kind platformKind,
        DeployLayout layout,
        Path lib,
        Path etc,
        Path data,
        @Nullable Path logs,
        @Nullable Path unitDirectory,
        @Nullable Path root,
        String java,
        Path jars,
        Path driverJar,
        String driverFileName,
        @Nullable Path winsw,
        @Nullable Path pgDump,
        @Nullable Path updaterSource,
        int mcpPort,
        int adminPort,
        String repo) {

    public InstallPlan {
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(platformKind, "platformKind");
        Objects.requireNonNull(layout, "layout");
        Objects.requireNonNull(lib, "lib");
        Objects.requireNonNull(etc, "etc");
        Objects.requireNonNull(data, "data");
        Objects.requireNonNull(java, "java");
        Objects.requireNonNull(jars, "jars");
        Objects.requireNonNull(driverJar, "driverJar");
        Objects.requireNonNull(driverFileName, "driverFileName");
        Objects.requireNonNull(repo, "repo");
        InstallOptions.requireValidPort(mcpPort, InstallOptions.MCP_PORT);
        InstallOptions.requireValidPort(adminPort, InstallOptions.ADMIN_PORT);
        if (mcpPort == adminPort) {
            throw new IllegalArgumentException("mcpPort and adminPort must differ");
        }
    }

    public String instanceName() {
        return layout.name();
    }

    /** The account that both services run as and that their files are made for. */
    public String serviceAccount() {
        return layout.serviceAccount();
    }

    public String mcpServiceName() {
        return layout.mcpName();
    }

    public String adminServiceName() {
        return layout.adminName();
    }

    public String updaterName() {
        return layout.name() + "-updater";
    }

    public String windowsTaskName() {
        return "VeridgerUpdater-" + layout.name();
    }

    public Path installedCliJar() {
        return lib.resolve(DeployLayout.CLI_JAR);
    }

    public Path stagedCliJar() {
        return jars.resolve(DeployLayout.CLI_JAR);
    }

    /** The installed jar that has the commands of the server ({@link DeployLayout#serverCommands}). */
    public Path installedServerCommands() {
        return DeployLayout.serverCommands(lib);
    }

    /** The staged jar that has the commands of the server ({@link DeployLayout#serverCommands}). */
    public Path stagedServerCommands() {
        return DeployLayout.serverCommands(jars);
    }

    public Path installedDriverJar() {
        return etc.resolve("drivers").resolve(driverFileName);
    }

    public Path ownerPasswordFile() {
        return lib.resolve("schema-update").resolve("owner-password");
    }

    public Path jdbcPasswordSecretFile() {
        return etc.resolve("secrets").resolve("common").resolve("ledger.jdbc.password");
    }

    public boolean automaticSchemaUpdates() {
        return pgDump != null;
    }

    /** Builds the exact {@code render-deploy} / {@code prepare-host} options list from this plan. */
    public List<String> renderArguments() {
        List<String> args = new ArrayList<>();
        args.add("--" + DeployOptions.PLATFORM + "=" + platformKind.optionValue());
        args.add("--" + DeployOptions.NAME + "=" + layout.name());
        if (platformKind == InstallPlatform.Kind.WINDOWS) {
            args.add("--" + DeployOptions.HOME + "=" + options.windowsHome(layout.name()));
        }
        args.add("--" + DeployOptions.JAVA + "=" + java);
        args.add("--" + DeployOptions.JDBC_URL + "=" + options.jdbcUrl());
        args.add("--" + DeployOptions.APP_ACCOUNT + "=" + options.appAccount());
        if (options.schema() != null) {
            args.add("--" + DeployOptions.SCHEMA + "=" + options.schema());
        }
        args.add("--" + DeployOptions.MCP_PORT + "=" + mcpPort);
        args.add("--" + DeployOptions.ADMIN_PORT + "=" + adminPort);
        if (options.mcpHost() != null) {
            args.add("--" + DeployOptions.MCP_HOST + "=" + options.mcpHost());
        }
        if (options.adminHost() != null) {
            args.add("--" + DeployOptions.ADMIN_HOST + "=" + options.adminHost());
        }
        // Windows names the account always: the settings that the child commands write have to say the one of this plan
        if (options.serviceAccount() != null || platformKind == InstallPlatform.Kind.WINDOWS) {
            args.add("--" + DeployOptions.SERVICE_ACCOUNT + "=" + layout.serviceAccount());
        }
        if (root != null) {
            args.add("--" + DeployOptions.ROOT + "=" + root);
        }
        return List.copyOf(args);
    }
}
