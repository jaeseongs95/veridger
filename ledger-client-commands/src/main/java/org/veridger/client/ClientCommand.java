// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import java.util.Objects;
import java.util.Optional;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.veridger.commandline.CommandName;

/** The commands of the client side, which run on the computer of the agents and the sources and reach the server over HTTP. */
@RequiredArgsConstructor
@Getter
public enum ClientCommand implements CommandName {

    ATTACHMENTS_PREPARE("attachments-prepare", "usage.attachments-prepare"),
    ATTACHMENTS_SEND("attachments-send", "usage.attachments-send"),
    ATTACHMENTS_UPLOAD("attachments-upload", "usage.attachments-upload"),
    ATTACHMENTS_DOWNLOAD("attachments-download", "usage.attachments-download"),
    TESTS_CONVERT("tests-convert", "usage.tests-convert"),
    TESTS_SCAN("tests-scan", "usage.tests-scan"),
    TESTS_COVERAGE("tests-coverage", "usage.tests-coverage"),
    TESTS_JOIN("tests-join", "usage.tests-join"),
    TESTS_UPLOAD("tests-upload", "usage.tests-upload"),
    TESTS_STATUS("tests-status", "usage.tests-status"),
    TESTS_SYNC("tests-sync", "usage.tests-sync"),
    /** Brings the sources of Veridger 17 over; removed in the next major version. */
    TESTS_MIGRATE("tests-migrate", "usage.tests-migrate"),
    MCP_CHECK("mcp-check", "usage.mcp-check");

    private final String cliName;
    /** Message key of this command line in the usage text. */
    private final String usageKey;

    /** The one place where a command line word becomes a command. */
    public static Optional<ClientCommand> parse(String word) {
        for (ClientCommand command : values()) {
            if (Objects.equals(command.cliName, word)) {
                return Optional.of(command);
            }
        }
        return Optional.empty();
    }
}
