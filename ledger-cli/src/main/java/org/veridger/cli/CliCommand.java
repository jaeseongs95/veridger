// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import java.util.Objects;
import java.util.Optional;

/** The commands this tool offers; the usage text lists them in this order. */
public enum CliCommand implements CommandName {

    SECRET_SET("secret-set"),
    TOKEN_GENERATE("token-generate"),
    DRIVER_REGISTER("driver-register"),
    MIGRATE("migrate"),
    SETUP("setup"),
    CRITERION_VERSION_LINKS("criterion-version-links"),
    PASSKEY_CODE("passkey-code"),
    PROJECT_ADD("project-add"),
    PROJECT_ATTR_SET("project-attr-set"),
    CODE_SET("code-set"),
    CODES("codes"),
    GRANT("grant"),
    REVOKE("revoke"),
    GRANTS("grants"),
    HOST_KEY_REGISTER("host-key-register"),
    HOST_KEY_REVOKE("host-key-revoke"),
    HOST_KEY_LIST("host-key-list"),
    OAUTH_CLIENT_ADD("oauth-client-add"),
    OAUTH_CLIENT_LIST("oauth-client-list"),
    OAUTH_GRANT_LIST("oauth-grant-list"),
    OAUTH_CLIENT_REVOKE("oauth-client-revoke"),
    OAUTH_GRANT_REVOKE("oauth-grant-revoke"),
    OAUTH_KEY_RETIRE("oauth-key-retire"),
    OAUTH_SETTING("oauth-setting"),
    OAUTH_KEY_ROTATE("oauth-key-rotate"),
    ATTACHMENTS_CHECK("attachments-check"),
    ATTACHMENTS_REKEY("attachments-rekey"),
    ATTACHMENTS_KEY_CREATE("attachments-key-create"),
    ATTACHMENTS_PREPARE("attachments-prepare"),
    ATTACHMENTS_SEND("attachments-send"),
    ATTACHMENTS_UPLOAD("attachments-upload"),
    ATTACHMENTS_DOWNLOAD("attachments-download"),
    TESTS_CONVERT("tests-convert"),
    TESTS_SCAN("tests-scan"),
    TESTS_UPLOAD("tests-upload"),
    TESTS_STATUS("tests-status"),
    TESTS_SYNC("tests-sync"),
    RULES_PUBLISH("rules-publish"),
    RULES_EXPORT("rules-export"),
    RULES_IMPORT("rules-import"),
    RULE_SET("rule-set"),
    MCP_CHECK("mcp-check"),
    RENDER_DEPLOY("render-deploy"),
    PREPARE_HOST("prepare-host"),
    INSTALL_DEFAULT("install-default"),
    /** Runs without the application context ({@link LedgerCliApplication}). */
    INSTALL("install"),
    /** Runs without the application context ({@link LedgerCliApplication}). */
    HOST_UPDATE("host-update");

    private final String cliName;

    CliCommand(String cliName) {
        this.cliName = cliName;
    }

    public String cliName() {
        return cliName;
    }

    /**
     * Whether the command works on the ledger database. The others never need it: a registered driver and a database that is
     * down or whose password is not stored yet must not stop them, so an installation that stopped half way can be run again
     * ({@code secret-set} has to be able to store the password that is missing).
     */
    public boolean usesDatabase() {
        return switch (this) {
            case SECRET_SET, TOKEN_GENERATE, ATTACHMENTS_PREPARE, ATTACHMENTS_SEND, ATTACHMENTS_UPLOAD,
                    ATTACHMENTS_DOWNLOAD, TESTS_CONVERT, TESTS_SCAN, TESTS_UPLOAD, TESTS_STATUS, TESTS_SYNC, MCP_CHECK, RENDER_DEPLOY,
                    PREPARE_HOST, INSTALL_DEFAULT, INSTALL, HOST_UPDATE -> false;
            default -> true;
        };
    }

    /** Message key of this command line in the usage text. */
    public String usageKey() {
        return "usage." + cliName;
    }

    /** The one place where a command line word becomes a command. */
    public static Optional<CliCommand> parse(String word) {
        for (CliCommand command : values()) {
            if (Objects.equals(command.cliName, word)) {
                return Optional.of(command);
            }
        }
        return Optional.empty();
    }
}
