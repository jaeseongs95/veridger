// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.secret;

import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.SecretOptions;
import org.veridger.files.ServiceRole;
import org.veridger.servertool.ServerErrorCode;

/**
 * The folders of the secret directory, one per use, and the one place that says which secret belongs in which. A process puts
 * only the folders it needs into its Spring {@code Environment}, so the MCP server never holds the secrets of the admin web and
 * the other way round. Spring Boot makes the names of the folders and files under a configuration tree the name of the property
 * (<a href="https://docs.spring.io/spring-boot/reference/features/external-config.html">Spring Boot external config</a>,
 * "Configuration Trees"). So each folder is imported as a tree of its own ({@code optional:configtree:<secrets>/<folder>/}), and
 * the secret directory itself is never imported.
 *
 * <p>The secrets are named by their property:
 *
 * <ul>
 * <li>{@link #COMMON}: {@code ledger.jdbc.password}, read by the MCP server, the admin web and {@code ledger-cli}.
 * <li>{@link #ADMIN}: {@code ledger.admin.token} and {@code ledger.admin.agent-token} (the admin token and the token of the
 *     agents that the admin web refuses) and the client secret of an OpenID Connect registration ({@code spring.security.oauth2.client.registration.<id>.client-secret}),
 *     read by the admin web only.
 * <li>{@link #MCP}: {@code ledger.mcp.token}, read by the MCP server and by {@code ledger-cli mcp-check}.
 * </ul>
 *
 * <p>The installer and the command line tool order the folders the same way ({@link #all()}); the key files of the attachments
 * are no secret of this directory and are kept outside every tree ({@code DeployLayout#attachmentKeyDirectory}).
 *
 * <p>The names of the secrets are {@link SecretOptions}, which also refuses them as options of a command line.
 */
@RequiredArgsConstructor
public enum SecretFolder {

    /** Read by both services and by the command line tool. */
    COMMON("common", Set.of(ServiceRole.MCP, ServiceRole.ADMIN)),
    /** Read by the admin web. */
    ADMIN("admin", Set.of(ServiceRole.ADMIN)),
    /** Read by the MCP server and {@code mcp-check}. */
    MCP("mcp", Set.of(ServiceRole.MCP));

    /** The secrets that have a name of their own, with their folders; the registrations of OpenID Connect are by pattern. */
    private static final Map<String, SecretFolder> NAMED = Map.of(
            SecretOptions.JDBC_PASSWORD, COMMON,
            SecretOptions.MCP_TOKEN, MCP,
            SecretOptions.ADMIN_TOKEN, ADMIN,
            SecretOptions.AGENT_TOKEN, ADMIN);

    /** The name of the folder below the secret directory. */
    @Getter
    private final String directory;
    /** The services that read what is in the folder. */
    @Getter
    private final Set<ServiceRole> readers;

    /** Every folder, in the order the installer makes them. */
    public static List<SecretFolder> all() {
        return List.of(values());
    }

    /**
     * The folder of a secret.
     *
     * @throws FailureException UNKNOWN_SECRET_NAME when the name is none of the secrets of the product (a secret that no
     *         process reads is a mistake, so it is refused before anything is asked or written; the name is not echoed)
     */
    public static SecretFolder of(SecretName name) {
        String value = name.value();
        if (NAMED.containsKey(value)) {
            return NAMED.get(value);
        }
        if (value.startsWith(SecretOptions.OIDC_PREFIX) && value.endsWith(SecretOptions.OIDC_SUFFIX)
                && value.length() > SecretOptions.OIDC_PREFIX.length() + SecretOptions.OIDC_SUFFIX.length()) {
            return ADMIN;
        }
        throw new FailureException(ServerErrorCode.UNKNOWN_SECRET_NAME);
    }
}
