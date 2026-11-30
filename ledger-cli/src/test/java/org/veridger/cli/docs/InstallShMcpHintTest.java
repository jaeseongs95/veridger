// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * R9-D0065: the last line of {@code deploy/install.sh} tells the operator how to check the MCP server. It names the service user
 * (the only account that reads the token), the instance and, when the installer was given a port, that port. The script is read as
 * text (it needs root and {@code useradd}; the other rows of the installers are in {@code InstallScriptsTest}).
 */
class InstallShMcpHintTest {

    private static List<String> code() {
        return Repository.read("deploy/install.sh").lines().filter(line -> !line.isBlank() && !line.strip().startsWith("#"))
                .toList();
    }

    @Test
    @DisplayName("R9-D0065: install.sh reads --mcp-port= for its port and still passes the option on to Java, and a run without the option has an empty hint address")
    void theMcpPortOptionIsReadAndPassedOn() {
        List<String> code = code();

        List<String> option = code.stream().filter(line -> line.strip().startsWith("--mcp-port=*)")).toList();
        assertThat(option).singleElement().satisfies(line -> assertThat(line)
                .contains("MCP_PORT_VAL=${arg#*=}")
                .contains("MCP_URL=\" --url=http://127.0.0.1:${arg#*=}/mcp\"")
                .contains("set -- \"$@\" \"$arg\""));
        assertThat(code).as("the hint address is empty until the option gives a port").contains("MCP_URL=");
    }

    @Test
    @DisplayName("R9-D0065: the last line of install.sh is the check as the service user of the instance, runuser -u $SVC -- $JAVA $JVM_OPTS -jar $LIB/ledger-cli.jar --ledger.secrets.instance=$NAME mcp-check, followed by the --url of the given port")
    void theLastLineIsTheCheckAsTheServiceUser() {
        List<String> code = code();

        String last = code.getLast();

        assertThat(last).startsWith("echo \"install.sh: done.");
        assertThat(last).contains("runuser -u $SVC -- $JAVA $JVM_OPTS -jar $LIB/ledger-cli.jar "
                + "--ledger.secrets.instance=$NAME mcp-check$MCP_URL\"");
        assertThat(last).as("the hint names no fixed port and no fixed instance").doesNotContain("127.0.0.1:")
                .doesNotContain("8765").doesNotContain("--ledger.secrets.instance=veridger");
    }
}
