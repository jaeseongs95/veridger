// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * the installer knows the public host name of the MCP server ({@code --mcp-host}), so it writes the address of the server
 * for the transfer of the attachments ({@code ledger.attachments.transfer.url}, {@code https://<name>}) into the settings of the MCP
 * server, where {@code artifact_begin} and {@code artifact_read} read it. Without a name nothing is written.
 */
@VeridgerKind("UNIT")
class TransferUrlSettingTest {

    private static Map<String, String> plain() {
        Map<String, String> values = new HashMap<>();
        values.put(DeployOptions.JAVA, "/usr/lib/jvm/java-25/bin/java");
        values.put(DeployOptions.JDBC_URL, "jdbc:postgresql://db.example.org:5432/ledger");
        values.put(DeployOptions.APP_ACCOUNT, "ledger_app");
        return values;
    }

    private static String file(List<RenderedFile> files, String path) {
        return files.stream().filter(f -> f.path().equals(path)).map(RenderedFile::content).findFirst().orElseThrow();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6329")
    @Test
    @DisplayName("with --mcp-host the settings of the MCP server hold the https address of that name for the transfer; no other settings file does")
    void theNameGivesTheAddress() {
        Map<String, String> values = plain();
        values.put(DeployOptions.MCP_HOST, "mcp.example.org");
        values.put(DeployOptions.ADMIN_HOST, "admin.example.org");

        List<RenderedFile> files = DeployTestBeans.render(values);

        assertThat(file(files, "/etc/veridger/mcp.yaml")).contains(
                "  attachments:\n    transfer:\n      url: 'https://mcp.example.org'\n");
        assertThat(file(files, "/etc/veridger/mcp.yaml")).doesNotContain("admin.example.org").doesNotContain("mcp-chunks");
        assertThat(file(files, "/etc/veridger/admin.yaml")).doesNotContain("transfer:");
        assertThat(file(files, "/etc/veridger/application.yaml")).doesNotContain("transfer:");
        // the loopback names stay first and the address comes after the allowed hosts, in the one block of the file
        String mcp = file(files, "/etc/veridger/mcp.yaml");
        assertThat(mcp.indexOf("allowed-hosts:")).isLessThan(mcp.indexOf("attachments:"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6330")
    @Test
    @DisplayName("without --mcp-host nothing about the transfer is written: the server gives no address and the client uses --url or the local server")
    void noNameNoAddress() {
        List<RenderedFile> files = DeployTestBeans.render(plain());

        assertThat(file(files, "/etc/veridger/mcp.yaml")).doesNotContain("transfer").doesNotContain("  attachments:");
        Map<String, String> adminOnly = plain();
        adminOnly.put(DeployOptions.ADMIN_HOST, "admin.example.org");
        assertThat(file(DeployTestBeans.render(adminOnly), "/etc/veridger/mcp.yaml")).doesNotContain("transfer");
    }
}
