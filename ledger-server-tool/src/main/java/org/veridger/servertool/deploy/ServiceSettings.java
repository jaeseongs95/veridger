// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.util.List;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.files.WindowsServiceAccount;
import org.veridger.servertool.deploy.DeployLayout.Platform;

/**
 * The settings of an installation, Spring Boot properties in YAML that are the same on every platform: {@code application.yaml}
 * (what the two services and the owner commands share: the JDBC URL, the account of the application, the schema), and one file per
 * service ({@code mcp.yaml}, {@code admin.yaml}: its port, its allowed hosts, for the admin web where the driver
 * registration is). The paths of the admin web's driver registration follow {@link DeployLayout}. No file holds a secret:
 * the passwords and tokens arrive from the secret store ({@code optional:configtree:} in {@code spring.config.import}).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ServiceSettings {

    /** Where {@link #shared} names the account of the services, when it is not the default of Windows. */
    private static final String ACCOUNT = "    account: ";
    /** Where {@link #shared} names the installation, whose name the virtual accounts have. */
    private static final String INSTALLATION = "    name: ";

    /** What the services and the owner commands share. */
    static String shared(DeployParameters p) {
        StringBuilder yaml = new StringBuilder();
        Text.line(yaml, Text.GENERATED);
        Text.line(yaml, "# Your own settings (for example ledger.admin.oidc.owner-email) belong in local.yaml next to this file: it is read after this one and never replaced.");
        Text.line(yaml, "ledger:");
        Text.line(yaml, "  jdbc:");
        Text.line(yaml, "    url: " + Text.quoted(p.jdbcUrl()));
        Text.line(yaml, "    username: " + Text.quoted(p.appAccount()));
        Text.line(yaml, "  schema:");
        Text.line(yaml, "    name: " + Text.quoted(p.schema()));
        // The attachments: where the files are and where the keys are (every key of the ten keeps its default). The key that new
        // uploads are written with, ledger.attachments.active-key-id, is not rendered: the installer cannot know it (setup makes
        // the first key and writes the id into local.yaml, which no run of the installer replaces; a rotation changes it there).
        Text.line(yaml, "  attachments:");
        Text.line(yaml, "    directory: " + Text.quoted(p.layout().attachmentDirectory()));
        Text.line(yaml, "    key-directory: " + Text.quoted(p.layout().attachmentKeyDirectory()));
        serviceAccount(yaml, p.layout());
        return yaml.toString();
    }

    /**
     * The account that the private files of a Windows installation are made for, so that every process that makes one knows it
     * (the installing user makes most of them). On Linux the files belong to the service user, who makes them.
     */
    private static void serviceAccount(StringBuilder yaml, DeployLayout layout) {
        if (layout.platform() == Platform.LINUX
                || Objects.equals(layout.serviceAccount(), DeployLayout.WINDOWS_SERVICE_ACCOUNT)) {
            return;
        }
        Text.line(yaml, "  service:");
        WindowsServiceAccount account = DeployLayout.windowsServiceAccount(layout.serviceAccount());
        Text.line(yaml, ACCOUNT + account.name());
        if (account == WindowsServiceAccount.VIRTUAL_SERVICE) {
            Text.line(yaml, INSTALLATION + Text.quoted(layout.name()));
        }
    }

    /** The account that a {@link #shared} file of a Windows installation names, by its lines. */
    static String serviceAccountOf(List<String> shared) {
        return shared.stream().filter(line -> line.startsWith(ACCOUNT))
                .map(line -> WindowsServiceAccount.valueOf(line.substring(ACCOUNT.length())).accountName())
                .findFirst().orElse(DeployLayout.WINDOWS_SERVICE_ACCOUNT);
    }

    static String mcp(DeployParameters p) {
        StringBuilder yaml = head(p.mcpPort());
        Text.line(yaml, "  mcp:");
        hosts(yaml, p.mcpHost());
        transferUrl(yaml, p.mcpHost());
        return yaml.toString();
    }

    /**
     * The address of the server for the transfer of the attachments, so that {@code artifact_begin} and {@code artifact_read} give it to
     * the client ({@code ledger-cli attachments-upload send} and {@code attachments-download} then need no {@code --url}): the name of the
     * operator's reverse proxy over https, which is what that name is (the proxy brings the certificate). Nothing is written without a name:
     * the server then gives no address and the client uses its own {@code --url} or the local server.
     */
    private static void transferUrl(StringBuilder yaml, @Nullable String mcpHost) {
        if (mcpHost == null) {
            return;
        }
        Text.line(yaml, "  attachments:");
        Text.line(yaml, "    transfer:");
        Text.line(yaml, "      url: " + Text.quoted("https://" + mcpHost));
    }

    static String admin(DeployParameters p) {
        StringBuilder yaml = head(p.adminPort());
        Text.line(yaml, "  admin:");
        hosts(yaml, p.adminHost());
        passkey(yaml, p.adminHost());
        Text.line(yaml, "    driver-file: " + Text.quoted(p.layout().driverStateDirectory() + "/jdbc-driver.yaml"));
        Text.line(yaml, "    driver-directory: " + Text.quoted(p.layout().etc() + "/drivers"));
        Text.line(yaml, "    mcp:");
        Text.line(yaml, "      health-url: " + Text.quoted("http://127.0.0.1:" + p.mcpPort() + "/healthz"));
        Text.line(yaml, "    update:");
        Text.line(yaml, "      directory: " + Text.quoted(p.layout().updateDirectory()));
        Text.line(yaml, "      schema-migration-marker: " + Text.quoted(p.layout().lib() + "/.schema-updates"));
        return yaml.toString();
    }

    /**
     * The passkey settings for the host name of the admin web, so that a remote installation needs no hand
     * edit: the {@code rp-id} is the name (a passkey belongs to one host name) and the one origin is {@code https://<name>}, the
     * address of the operator's reverse proxy. Nothing is written without a name: the admin web then derives {@code localhost}
     * and {@code http://localhost:<port>}.
     */
    private static void passkey(StringBuilder yaml, @Nullable String adminHost) {
        if (adminHost == null) {
            return;
        }
        Text.line(yaml, "    passkey:");
        Text.line(yaml, "      rp-id: " + Text.quoted(adminHost));
        Text.line(yaml, "      origins:");
        Text.line(yaml, "        - " + Text.quoted("https://" + adminHost));
    }

    /** The port, up to the key {@code ledger:} (left open for the service). Both servers listen on loopback only (fixed in code, not a setting). */
    private static StringBuilder head(int port) {
        StringBuilder yaml = new StringBuilder();
        Text.line(yaml, Text.GENERATED);
        Text.line(yaml, "server:");
        Text.line(yaml, "  port: " + port);
        Text.line(yaml, "ledger:");
        return yaml;
    }

    /** The loopback names (the health check and a local call), always, and the one host name of the operator's proxy when there is one. */
    private static void hosts(StringBuilder yaml, @Nullable String publicHost) {
        Text.line(yaml, "    allowed-hosts:");
        Text.line(yaml, "      - '127.0.0.1'");
        Text.line(yaml, "      - 'localhost'");
        if (publicHost != null) {
            Text.line(yaml, "      - " + Text.quoted(publicHost));
        }
    }
}
