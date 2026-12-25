// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.veridger.client.ClientCommand;
import org.veridger.commandline.CommandName;
import org.veridger.commandline.migration.MigrationStep;
import org.veridger.servertool.ServerCommand;

/** Every command of {@code ledger-cli}, of the client side and of the server side; the usage text lists them in this order. */
@RequiredArgsConstructor
public enum CliCommand implements CommandName {

    SECRET_SET(ServerCommand.SECRET_SET),
    TOKEN_GENERATE(ServerCommand.TOKEN_GENERATE),
    DRIVER_REGISTER(ServerCommand.DRIVER_REGISTER),
    MIGRATE(ServerCommand.MIGRATE),
    SETUP(ServerCommand.SETUP),
    CRITERION_VERSION_LINKS(ServerCommand.CRITERION_VERSION_LINKS),
    PASSKEY_CODE(ServerCommand.PASSKEY_CODE),
    PROJECT_ADD(ServerCommand.PROJECT_ADD),
    PROJECT_ATTR_SET(ServerCommand.PROJECT_ATTR_SET),
    CODE_SET(ServerCommand.CODE_SET),
    CODES(ServerCommand.CODES),
    GRANT(ServerCommand.GRANT),
    REVOKE(ServerCommand.REVOKE),
    GRANTS(ServerCommand.GRANTS),
    HOST_KEY_REGISTER(ServerCommand.HOST_KEY_REGISTER),
    HOST_KEY_REVOKE(ServerCommand.HOST_KEY_REVOKE),
    HOST_KEY_LIST(ServerCommand.HOST_KEY_LIST),
    OAUTH_CLIENT_ADD(ServerCommand.OAUTH_CLIENT_ADD),
    OAUTH_CLIENT_LIST(ServerCommand.OAUTH_CLIENT_LIST),
    OAUTH_GRANT_LIST(ServerCommand.OAUTH_GRANT_LIST),
    OAUTH_CLIENT_REVOKE(ServerCommand.OAUTH_CLIENT_REVOKE),
    OAUTH_GRANT_REVOKE(ServerCommand.OAUTH_GRANT_REVOKE),
    OAUTH_KEY_RETIRE(ServerCommand.OAUTH_KEY_RETIRE),
    OAUTH_SETTING(ServerCommand.OAUTH_SETTING),
    OAUTH_KEY_ROTATE(ServerCommand.OAUTH_KEY_ROTATE),
    ATTACHMENTS_CHECK(ServerCommand.ATTACHMENTS_CHECK),
    ATTACHMENTS_REKEY(ServerCommand.ATTACHMENTS_REKEY),
    ATTACHMENTS_KEY_CREATE(ServerCommand.ATTACHMENTS_KEY_CREATE),
    ATTACHMENTS_PREPARE(ClientCommand.ATTACHMENTS_PREPARE),
    ATTACHMENTS_SEND(ClientCommand.ATTACHMENTS_SEND),
    ATTACHMENTS_UPLOAD(ClientCommand.ATTACHMENTS_UPLOAD),
    ATTACHMENTS_DOWNLOAD(ClientCommand.ATTACHMENTS_DOWNLOAD),
    TESTS_CONVERT(ClientCommand.TESTS_CONVERT),
    TESTS_SCAN(ClientCommand.TESTS_SCAN),
    TESTS_UPLOAD(ClientCommand.TESTS_UPLOAD),
    TESTS_STATUS(ClientCommand.TESTS_STATUS),
    TESTS_SYNC(ClientCommand.TESTS_SYNC),
    /** The client reads and changes the sources, the server the ledger database: the step decides ({@link MigrationStep}). */
    TESTS_MIGRATE(ClientCommand.TESTS_MIGRATE),
    RULES_PUBLISH(ServerCommand.RULES_PUBLISH),
    RULES_EXPORT(ServerCommand.RULES_EXPORT),
    RULES_IMPORT(ServerCommand.RULES_IMPORT),
    RULE_SET(ServerCommand.RULE_SET),
    MCP_CHECK(ClientCommand.MCP_CHECK),
    RENDER_DEPLOY(ServerCommand.RENDER_DEPLOY),
    PREPARE_HOST(ServerCommand.PREPARE_HOST),
    INSTALL_DEFAULT(ServerCommand.INSTALL_DEFAULT),
    INSTALL(ServerCommand.INSTALL),
    HOST_UPDATE(ServerCommand.HOST_UPDATE);

    /** The command of the side that runs it. */
    private final CommandName command;

    @Override
    public String cliName() {
        return command.cliName();
    }

    @Override
    public String usageKey() {
        return command.usageKey();
    }

    /** Whether the command is one of the client side. */
    boolean ofClient() {
        return command instanceof ClientCommand;
    }

    /** The one place where a command line word becomes a command. */
    public static Optional<CliCommand> parse(String word) {
        for (CliCommand command : values()) {
            if (Objects.equals(command.cliName(), word)) {
                return Optional.of(command);
            }
        }
        return Optional.empty();
    }
}
