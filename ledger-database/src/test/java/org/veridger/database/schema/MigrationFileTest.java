// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/** Which entries of a schema location are schema files: a readable file with a name, even an empty one with an extension; not a directory and not an empty file without an extension. */
@VeridgerKind("UNIT")
class MigrationFileTest {

    @TempDir
    Path location;

    private List<MigrationFile> load() {
        return MigrationFile.load(new PathMatchingResourcePatternResolver(), location.toUri().toString());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5877")
    @Test
    @DisplayName("the files of a location load in version order with LF line ends; a directory and an empty file without an extension "
            + "are passed over, an empty schema file is kept")
    void entriesThatAreNoFilesArePassedOver() throws IOException {
        Files.writeString(location.resolve("V2__empty.sql"), "");
        Files.writeString(location.resolve("V1__first.sql"), "SELECT 1;\r\nSELECT 2;\r\n");
        Files.writeString(location.resolve("README"), "");
        Files.createDirectory(location.resolve("drafts"));

        List<MigrationFile> files = load();

        assertThat(files).extracting(MigrationFile::version, MigrationFile::fileName).containsExactly(tuple(1, "V1__first.sql"),
                tuple(2, "V2__empty.sql"));
        assertThat(files.get(0).text()).isEqualTo("SELECT 1;\nSELECT 2;\n");
        assertThat(files.get(1).text()).isEmpty();
        assertThat(MigrationFile.latestVersion(new PathMatchingResourcePatternResolver(), location.toUri().toString())).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5878")
    @ParameterizedTest
    @ValueSource(strings = {"NOTES", "v1__x.sql", "V1_x.sql", "V01__x.sql", "V1__x.txt", "V1__X.sql", "V1x.sql",
            "V1000000000__x.sql", "V9999999999999999999__x.sql"})
    @DisplayName("a file with content and another name is an error that names it, not passed over")
    void aFileWithAnotherNameIsAnError(String name) throws IOException {
        Files.writeString(location.resolve(name), "SELECT 1;");

        assertThatThrownBy(this::load).isInstanceOfSatisfying(InfrastructureException.class, error -> {
            assertThat(error.code()).isEqualTo(InfrastructureCode.SCHEMA_FILE_NAME_INVALID);
            assertThat(error.args()).containsExactly(name);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8066")
    @Test
    @DisplayName("a location without the slash at its end is the same folder, and what stands beside it is not looked at")
    void aLocationWithoutTheSlashAtItsEnd() throws IOException {
        Path folder = Files.createDirectory(location.resolve("db"));
        Files.writeString(folder.resolve("V1__first.sql"), "SELECT 1;");
        Files.writeString(location.resolve("db.txt"), "not a schema file");
        String slashed = folder.toUri().toString();
        assertThat(slashed).endsWith("/");

        assertThat(MigrationFile.load(new PathMatchingResourcePatternResolver(), slashed.substring(0, slashed.length() - 1)))
                .isEqualTo(MigrationFile.load(new PathMatchingResourcePatternResolver(), slashed)).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5879")
    @Test
    @DisplayName("two files of one version are an error")
    void twoFilesOfOneVersionAreAnError() throws IOException {
        Files.writeString(location.resolve("V1__first.sql"), "SELECT 1;");
        Files.writeString(location.resolve("V1__again.sql"), "SELECT 2;");

        assertThatThrownBy(this::load).isInstanceOfSatisfying(InfrastructureException.class, error -> {
            assertThat(error.code()).isEqualTo(InfrastructureCode.SCHEMA_VERSION_DUPLICATE);
            assertThat(error.args()).containsExactly("1");
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5880")
    @Test
    @DisplayName("an empty location has no files and version 0")
    void anEmptyLocationHasNoFiles() {
        assertThat(load()).isEmpty();
        assertThat(MigrationFile.latestVersion(new PathMatchingResourcePatternResolver(), location.toUri().toString())).isZero();
    }
}
