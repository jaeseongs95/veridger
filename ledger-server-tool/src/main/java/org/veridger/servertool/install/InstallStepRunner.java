// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.install;

import java.io.IOException;
import java.util.List;
import java.util.Set;

import org.veridger.servertool.deploy.AotStart;

/**
 * Boundary invoking verified {@code ledger-server-tool.jar} subcommands and post-start health checks during installation.
 */
interface InstallStepRunner {

    void renderDeployCheck(InstallPlan plan) throws IOException, InterruptedException;

    /**
     * Checks that nothing listens on the two ports of the installation. Call it once its own services are stopped.
     *
     * @throws IOException naming the port that another program holds
     */
    void requireFreePorts(InstallPlan plan) throws IOException;

    /** Runs {@code prepare-host}; returns what it warned about, empty when nothing. */
    String prepareHost(InstallPlan plan) throws IOException, InterruptedException;

    void secretSetJdbcPassword(InstallPlan plan) throws IOException, InterruptedException;

    /** Generates or keeps {@code ledger.admin.token}; returns printable output for newly created tokens. */
    String tokenGenerateAdmin(InstallPlan plan) throws IOException, InterruptedException;

    /** Generates or keeps {@code ledger.mcp.token} (copied to admin agent-token); returns printable output. */
    String tokenGenerateMcp(InstallPlan plan) throws IOException, InterruptedException;

    String driverRegister(InstallPlan plan) throws IOException, InterruptedException;

    void initAttachmentKey(InstallPlan plan) throws IOException, InterruptedException;

    void hostUpdateProvision(InstallPlan plan) throws IOException, InterruptedException;

    void setup(InstallPlan plan, boolean useProvisionedOwnerPassword) throws IOException, InterruptedException;

    void verifyHealth(InstallPlan plan) throws IOException, InterruptedException;

    /** As {@link #verifyHealth(InstallPlan)}, without the servers of the services in {@code keptOff}. */
    default void verifyHealth(InstallPlan plan, Set<String> keptOff) throws IOException, InterruptedException {
        verifyHealth(plan);
    }

    /** Makes the AOT caches of the installed programs; the answer names those that have no complete one. */
    List<AotStart.Uncached> buildAotCaches(InstallPlan plan) throws InterruptedException;

    /** Removes what the caches of earlier runs left. */
    void removeUnusedAotCaches(InstallPlan plan) throws IOException;
}
