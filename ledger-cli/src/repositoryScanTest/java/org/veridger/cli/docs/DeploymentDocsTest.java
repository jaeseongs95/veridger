// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The deployment documents say what the code, the workflows and the scripts do, in both languages. */
@VeridgerKind("UNIT")
class DeploymentDocsTest {

    private static final Pattern DRIVER_FILE_DEFAULT = Pattern.compile("@DefaultValue\\(\"([^\"]+)\"\\) Path driverFile");
    private static final Pattern DRIVER_FILE_ROW = Pattern.compile("(?m)^\\| `ledger\\.admin\\.driver-file` .*`(/[^`]+)` \\|$");
    private static final Pattern CHECKED_SCHEMA = Pattern.compile("\"V(\\d+)__\\w+\\.sql\", List\\.of\\(\\s*Check\\.");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7148")
    @Test
    @DisplayName("every command that checks the provenance of the image reads it from the registry, where the publication stores it")
    void theProvenanceIsReadFromTheRegistry() {
        String workflow = Repository.read(".github/workflows/docker-publish.yml");
        assertThat(workflow).contains("push-to-registry: true", "create-storage-record: false");
        for (String text : List.of(workflow, Repository.read("docs/docker.md"), Repository.read("docs/docker.ko.md"))) {
            assertThat(text.lines().filter(line -> line.contains("gh attestation verify"))).hasSize(1)
                    .allMatch(line -> line.contains(" --bundle-from-oci"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7149")
    @ParameterizedTest
    @ValueSource(strings = {"docs/docker.md", "docs/docker.ko.md"})
    @DisplayName("the Docker guide opens the configuration without secrets to the user of the containers and keeps the secrets closed")
    void theContainersCanReadTheirConfiguration(String guide) {
        assertThat(Repository.read(guide)).contains("install -d -m 0755 config config/drivers\n", "install -d -m 0700 secrets\n",
                "`chmod 0644 config/drivers/*.jar`", "`chmod 0644 config/*.yaml`", "chmod 0400 secrets/*\n");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7150")
    @ParameterizedTest
    @ValueSource(strings = {"docs/installation.md", "docs/installation.ko.md"})
    @DisplayName("the installation guide names the default of the driver registration file that the admin web has")
    void theDriverFileDefaultIsTheOneOfTheCode(String guide) {
        String path = only(DRIVER_FILE_DEFAULT,
                Repository.read("ledger-admin-web/src/main/java/org/veridger/admin/app/LedgerAdminProperties.java"));
        assertThat(only(DRIVER_FILE_ROW, Repository.read(guide))).isEqualTo(path);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7151")
    @ParameterizedTest
    @ValueSource(strings = {"docs/installation.md", "docs/installation.ko.md"})
    @DisplayName("the installation guide turns on the schema updates with the option that both installers have")
    void theSchemaUpdatesAreTurnedOnWithAnOption(String guide) {
        assertThat(Repository.read(guide)).contains("`--pg-dump=<path>`").doesNotContain("VERIDGER_PG_DUMP");
        assertThat(Repository.read("deploy/install.cmd")).contains(" --pg-dump ");
        assertThat(Repository.read("deploy/install.sh")).contains("--pg-dump=*)");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7152")
    @ParameterizedTest
    @ValueSource(strings = {"docs/operations.md", "docs/operations.ko.md"})
    @DisplayName("the operations guide names every schema version that checks the data first, and both codes with which migrate can stop before it changes anything")
    void everyDataCheckIsDescribed(String guide) {
        String checks = Repository.read(
                "ledger-database/src/main/java/org/veridger/database/repository/MigrationDataCheckRepository.java");
        Set<String> versions = new TreeSet<>();
        CHECKED_SCHEMA.matcher(checks).results().map(match -> match.group(1)).forEach(versions::add);
        assertThat(versions).as("the checks were found").hasSizeGreaterThanOrEqualTo(2);

        String text = Repository.read(guide);
        String procedure = text.lines().filter(line -> line.startsWith("- ") && line.contains("`SCHEMA_DATA_CONFLICT`"))
                .findFirst().orElseThrow();
        assertThat(versions).allMatch(version -> procedure.contains("`V" + version + "`"));
        assertThat(procedure).contains("`UPGRADE_UNFINISHED`");
        assertThat(text.lines().filter(line -> line.startsWith("| `migrate`"))).anyMatch(row -> row.contains("`SCHEMA_DATA_CONFLICT`"))
                .anyMatch(row -> row.contains("`UPGRADE_UNFINISHED`") && row.contains("`17.0.2`"));
    }

    private static String only(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        List<String> found = matcher.results().map((MatchResult match) -> match.group(1)).toList();
        assertThat(found).as(pattern.pattern()).hasSize(1);
        return found.getFirst();
    }
}
