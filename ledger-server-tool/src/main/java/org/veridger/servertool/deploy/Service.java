// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.util.List;
import org.veridger.servertool.secret.SecretFolder;

/**
 * One of the two services of an instance, as every platform runs it: a name, a jar, the settings file of its own and the folders
 * of the secrets it reads. The arguments of the Java command line are the same on every platform; only the surrounding wrapper (a
 * systemd unit, a WinSW configuration) differs.
 *
 * @param name          the name of the service (unit name, service id)
 * @param description   what it is
 * @param program       the program that it runs
 * @param settingsFile  the settings file of this service below {@code etc} (it holds the port and the allowed hosts)
 * @param secretFolders the folders of the secrets below the secret directory that the service imports, and no others: the two
 *                      services run as one operating system user, so the files could be read by either, but what a process
 *                      does not import is not in its {@code Environment}; see {@link SecretFolder}
 */
record Service(String name, String description, AotStart.Program program, String settingsFile,
        List<SecretFolder> secretFolders) {

    static Service mcp(DeployLayout layout) {
        return new Service(layout.mcpName(), "the ledger MCP server", AotStart.Program.MCP, "mcp.yaml",
                List.of(SecretFolder.COMMON, SecretFolder.MCP));
    }

    static Service admin(DeployLayout layout) {
        return new Service(layout.adminName(), "the ledger admin web", AotStart.Program.ADMIN, "admin.yaml",
                List.of(SecretFolder.COMMON, SecretFolder.ADMIN));
    }

    /**
     * {@code <the service JVM preset> @<the argument file of its program> --spring.config.import=<the sources of this service>}
     * ({@link JvmPreset}, {@link AotStart}).
     */
    String arguments(DeployLayout layout) {
        return JvmPreset.serviceProgram(program.argumentsFile(layout.lib())) + " --spring.config.import="
                + DeployRenderer.configImport(layout, this);
    }
}
