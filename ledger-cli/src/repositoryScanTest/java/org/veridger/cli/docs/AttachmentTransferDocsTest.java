// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * the guides tell, in both languages, how a file reaches the server after the transfer address and the owner's switch of
 * {@code artifact_chunk}: the {@code transferUrl} of the data object and the settings that make it and that turn the tool on, the
 * refusal of the tool and of an address that the CLI does not accept, and the {@code ledger-cli} command that the installers of the
 * client hook put on the PC.
 */
@VeridgerKind("UNIT")
class AttachmentTransferDocsTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6062")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("the guides name transferUrl, the two settings (the address and the owner's switch of artifact_chunk), their default, ARTIFACT_MCP_CHUNK_DISABLED, ATTACHMENTS_TRANSFER_URL_INVALID, and the ledger-cli command of the installers of the client hook with --cli-bin")
    void theGuidesTellTheTransferPath(Language language) {
        var spans = language.guide().codeSpans();

        assertThat(spans).contains("transferUrl", "ledger.attachments.transfer.url", "ledger.attachments.transfer.mcp-chunks",
                "ARTIFACT_MCP_CHUNK_DISABLED", "ATTACHMENTS_TRANSFER_URL_INVALID", "--cli-bin=<dir>", "ledger-cli.cmd",
                "https://<name>");
        String installation = Repository.read("docs/installation" + (language == Language.KO ? ".ko.md" : ".md"));
        assertThat(installation.lines().filter(line -> line.startsWith("| `ledger.attachments.transfer.url` |")).toList()).hasSize(1);
        assertThat(installation.lines().filter(line -> line.startsWith("| `ledger.attachments.transfer.mcp-chunks` |")).toList())
                .hasSize(1).allSatisfy(line -> assertThat(line).contains("`false`", "`true`", "`local.yaml`"));
        String hooks = Repository.read("docs/client-hooks" + (language == Language.KO ? ".ko.md" : ".md"));
        assertThat(hooks).contains("ledger-cli.jar", "~/.local/bin", "WindowsApps", "--cli-bin=<dir>");
    }
}
