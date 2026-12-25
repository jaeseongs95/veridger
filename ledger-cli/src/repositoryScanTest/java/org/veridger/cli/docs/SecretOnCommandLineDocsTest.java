// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * (ARC-035; defect): no document, source, message or installer offers a secret as an option of the
 * command line, and the administration guide says that the runner refuses one, in both languages.
 */
@VeridgerKind("UNIT")
class SecretOnCommandLineDocsTest {

    /** {@code --ledger.<secret>}, {@code --spring.security.oauth2.client.registration.<id>.client-secret} and {@code --spring.application.json}. */
    private static final Pattern ARGV_SECRET = Pattern.compile("--(ledger\\.(jdbc\\.password|mcp\\.token|import\\.source\\.password|"
            + "admin\\.token|admin\\.agent-token)|spring\\.security\\.oauth2\\.client\\.registration\\.\\S*client-secret|"
            + "spring\\.application\\.json)");

    private static List<Path> offered() {
        List<Path> files = new ArrayList<>();
        // the guides and the pages of the clients; the release notes tell what an earlier release offered, and the test cases
        // (docs/testing) name the options that the tests refuse
        for (Path file : Repository.files("docs", ".md")) {
            String name = file.toString().replace('\\', '/');
            if (!name.contains("/release-notes/") && !name.contains("/testing/")) {
                files.add(file);
            }
        }
        files.addAll(Repository.files("clients", ".md"));
        files.addAll(Repository.files("deploy", ".sh"));
        files.addAll(Repository.files("deploy", ".cmd"));
        for (String module : List.of("ledger-cli", "ledger-command-line", "ledger-client-commands", "ledger-server-tool")) {
            files.addAll(Repository.files(module + "/src/main", ".java"));
            files.addAll(Repository.files(module + "/src/main", ".properties"));
        }
        return files;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6204")
    @Test
    @DisplayName("no guide, page of a client, installer, main source or message offers a secret as an option (--ledger.mcp.token=<token> and the like)")
    void nothingOffersASecretOnTheCommandLine() {
        List<String> offering = offered().stream().filter(file -> ARGV_SECRET.matcher(Repository.read(file)).find())
                .map(Path::toString).toList();

        assertThat(offering).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6205")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("the administration guide says in both languages that a secret option is refused (SECRET_ON_COMMAND_LINE, exit code 2, spring.application.json) and that secret-set stores it, and the mcp-check row has no token option")
    void theAdministrationGuideTellsTheRefusal(Language language) {
        String file = "docs/administration" + (language == Language.KO ? ".ko.md" : ".md");
        String text = Repository.read(file);

        assertThat(text).contains("`SECRET_ON_COMMAND_LINE`").contains("`spring.application.json`").contains("`secret-set`")
                .contains("`ledger.admin.agent-token`");
        assertThat(text.lines().filter(line -> line.startsWith("| `mcp-check` |")).toList()).hasSize(1)
                .allSatisfy(row -> assertThat(row).contains("`mcp-check [--url=<url>] [--oauth]`").contains("`secret-set ledger.mcp.token`")
                        .doesNotContain("--ledger.mcp.token"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6206")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("the administration guide says in both languages that an option whose value is a JDBC URL with a password is refused too (the parameter password after ? or ;, or user:password@) and that the password is stored as ledger.jdbc.password")
    void theAdministrationGuideTellsTheUrlRefusal(Language language) {
        String text = Repository.read("docs/administration" + (language == Language.KO ? ".ko.md" : ".md"));

        assertThat(text).contains("`?password=...`").contains("`;password=...`").contains("`user:password@host`")
                .contains("`password`").contains("`ledger.jdbc.password`");
    }
}
