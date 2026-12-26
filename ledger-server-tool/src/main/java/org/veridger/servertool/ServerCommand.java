// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import java.util.Objects;
import java.util.Optional;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.veridger.commandline.CommandName;
import org.veridger.commandline.StandaloneCommand;

/** The commands of the server side: the work of the owner on the ledger database, and the installation and care of the server. */
@RequiredArgsConstructor
@Getter
public enum ServerCommand implements CommandName {

    SECRET_SET("secret-set", "usage.secret-set"),
    TOKEN_GENERATE("token-generate", "usage.token-generate"),
    DRIVER_REGISTER("driver-register", "usage.driver-register"),
    MIGRATE("migrate", "usage.migrate"),
    SETUP("setup", "usage.setup"),
    CRITERION_VERSION_LINKS("criterion-version-links", "usage.criterion-version-links"),
    PASSKEY_CODE("passkey-code", "usage.passkey-code"),
    PROJECT_ADD("project-add", "usage.project-add"),
    PROJECT_ATTR_SET("project-attr-set", "usage.project-attr-set"),
    CODE_SET("code-set", "usage.code-set"),
    CODES("codes", "usage.codes"),
    GRANT("grant", "usage.grant"),
    REVOKE("revoke", "usage.revoke"),
    GRANTS("grants", "usage.grants"),
    HOST_KEY_REGISTER("host-key-register", "usage.host-key-register"),
    HOST_KEY_REVOKE("host-key-revoke", "usage.host-key-revoke"),
    HOST_KEY_LIST("host-key-list", "usage.host-key-list"),
    OAUTH_CLIENT_ADD("oauth-client-add", "usage.oauth-client-add"),
    OAUTH_CLIENT_LIST("oauth-client-list", "usage.oauth-client-list"),
    OAUTH_GRANT_LIST("oauth-grant-list", "usage.oauth-grant-list"),
    OAUTH_CLIENT_REVOKE("oauth-client-revoke", "usage.oauth-client-revoke"),
    OAUTH_GRANT_REVOKE("oauth-grant-revoke", "usage.oauth-grant-revoke"),
    OAUTH_KEY_RETIRE("oauth-key-retire", "usage.oauth-key-retire"),
    OAUTH_SETTING("oauth-setting", "usage.oauth-setting"),
    OAUTH_KEY_ROTATE("oauth-key-rotate", "usage.oauth-key-rotate"),
    ATTACHMENTS_CHECK("attachments-check", "usage.attachments-check"),
    ATTACHMENTS_REKEY("attachments-rekey", "usage.attachments-rekey"),
    ATTACHMENTS_KEY_CREATE("attachments-key-create", "usage.attachments-key-create"),
    /** Brings the sources of Veridger 17 over; removed in the next major version. */
    TESTS_MIGRATE("tests-migrate", "usage.tests-migrate"),
    RULES_PUBLISH("rules-publish", "usage.rules-publish"),
    RULES_EXPORT("rules-export", "usage.rules-export"),
    RULES_IMPORT("rules-import", "usage.rules-import"),
    RULE_SET("rule-set", "usage.rule-set"),
    RENDER_DEPLOY("render-deploy", "usage.render-deploy"),
    PREPARE_HOST("prepare-host", "usage.prepare-host"),
    INSTALL_DEFAULT("install-default", "usage.install-default"),
    /** Runs without the application context ({@link StandaloneCommand}). */
    INSTALL("install", "usage.install"),
    /** Runs without the application context ({@link StandaloneCommand}). */
    HOST_UPDATE("host-update", "usage.host-update");

    private final String cliName;
    /** Message key of this command line in the usage text. */
    private final String usageKey;

    /**
     * Whether the command works on the ledger database. The others never need it: a registered driver and a database that is
     * down or whose password is not stored yet must not stop them, so an installation that stopped half way can be run again
     * ({@code secret-set} has to be able to store the password that is missing).
     */
    public boolean usesDatabase() {
        return switch (this) {
            case SECRET_SET, TOKEN_GENERATE, RENDER_DEPLOY, PREPARE_HOST, INSTALL_DEFAULT, INSTALL, HOST_UPDATE -> false;
            default -> true;
        };
    }

    /** The one place where a command line word becomes a command. */
    public static Optional<ServerCommand> parse(String word) {
        for (ServerCommand command : values()) {
            if (Objects.equals(command.cliName, word)) {
                return Optional.of(command);
            }
        }
        return Optional.empty();
    }
}
