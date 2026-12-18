// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.seed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.veridger.adapter.junit5.VeridgerCase;

/**
 * TXD-009: the H2 file of the bundle is opened from a {@link Path}, never from a URL edited as text: a path or an option that could
 * carry a setting of H2 (its separator {@code ;}, a control character) or point to another machine is refused before H2 sees it.
 */
class SeedDatabaseTest {

    @TempDir
    Path directory;

    @Test
    @VeridgerCase(kind = "INT", testRef = "org.veridger.seed.SeedDatabaseTest.opensByPath()")
    @DisplayName("TXD-009 a bundle file in a folder with a space and a non-ASCII letter is made at that path; a name that does not "
            + "end with .mv.db, a bare .mv.db and absent arguments are refused")
    void opensTheFileAtItsPath() throws IOException, SQLException {
        Path folder = Files.createDirectories(directory.resolve("seed dir 한글"));
        Path file = folder.resolve("bundle.mv.db");

        try (Connection connection = SeedDatabase.open(file, Map.of())) {
            assertThat(connection.isValid(1)).isTrue();
        }

        assertThat(file).isRegularFile();
        assertThatThrownBy(() -> SeedDatabase.open(folder.resolve("bundle.txt"), Map.of())).isInstanceOf(SQLException.class)
                .hasMessageContaining(".mv.db");
        assertThatThrownBy(() -> SeedDatabase.open(folder.resolve(".mv.db"), Map.of())).isInstanceOf(SQLException.class)
                .hasMessageContaining(".mv.db");
    }

    @ParameterizedTest
    @NullSource
    @DisplayName("no bundle file (null) is refused before anything is opened")
    void noFileIsRefused(Path none) {
        assertThatThrownBy(() -> SeedDatabase.open(none, Map.of())).isInstanceOf(SQLException.class);
    }

    @ParameterizedTest
    @NullSource
    @DisplayName("no options (null) are refused before anything is opened")
    void noOptionsAreRefused(Map<String, String> none) {
        assertThatThrownBy(() -> SeedDatabase.open(Path.of("bundle.mv.db"), none)).isInstanceOf(SQLException.class);
    }

    @Test
    @VeridgerCase(kind = "INT", testRef = "org.veridger.seed.SeedDatabaseTest.propertiesEnforceReadOnlyAndIfExists()")
    @DisplayName("TXD-009 the options reach H2 as connection properties: IFEXISTS does not make a missing file, ACCESS_MODE_DATA=r "
            + "refuses a write")
    void optionsReachH2AsProperties() throws SQLException {
        Path missing = directory.resolve("missing.mv.db");
        Path existing = directory.resolve("existing.mv.db");
        try (Connection writable = SeedDatabase.open(existing, Map.of()); Statement statement = writable.createStatement()) {
            statement.execute("CREATE TABLE t (id INT)");
        }

        assertThatThrownBy(() -> SeedDatabase.open(missing, Map.of("IFEXISTS", "TRUE"))).isInstanceOf(SQLException.class);
        assertThat(missing).doesNotExist();
        try (Connection readOnly = SeedDatabase.open(existing, Map.of("ACCESS_MODE_DATA", "r", "IFEXISTS", "TRUE"));
                Statement statement = readOnly.createStatement()) {
            assertThat(statement.executeQuery("SELECT COUNT(*) FROM t").next()).isTrue();
            assertThatThrownBy(() -> statement.execute("CREATE TABLE t2 (id INT)")).isInstanceOf(SQLException.class);
        }
    }

    static Stream<Arguments> refusedOptions() {
        Map<String, String> nullName = new HashMap<>();
        nullName.put(null, "TRUE");
        Map<String, String> nullValue = new HashMap<>();
        nullValue.put("IFEXISTS", null);
        return Stream.of(Arguments.of(Map.of("KEY;BAD", "1")), Arguments.of(Map.of("IFEXISTS", "TRUE;INIT=x")),
                Arguments.of(Map.of("IFEXISTS", "TR\u0001UE")), Arguments.of(Map.of(" ", "TRUE")),
                Arguments.of(Map.of("IFEXISTS", " ")), Arguments.of(nullName), Arguments.of(nullValue));
    }

    @ParameterizedTest
    @MethodSource("refusedOptions")
    @DisplayName("TXD-009 an option whose name or value is absent, blank or holds ';' or a control character is refused")
    void unsafeOptionsAreRefused(Map<String, String> options) {
        Path file = directory.resolve("valid.mv.db");

        assertThatThrownBy(() -> SeedDatabase.open(file, options)).isInstanceOf(SQLException.class)
                .hasMessageContaining("invalid H2 connection option");
        assertThat(file).doesNotExist();
    }

    @Test
    @VeridgerCase(kind = "INT", testRef = "org.veridger.seed.SeedDatabaseTest.rejectsSemicolonControlUncAndInvalidOptions()")
    @DisplayName("TXD-009 a path with a semicolon in a folder or in the file name, or with a control character, and a path on another "
            + "machine (all four prefixes of a UNC path) are refused before H2 is asked")
    void unsafePathsAreRefused() throws IOException {
        Path semicolonFolder = Files.createDirectories(directory.resolve("dir;NONEXISTENT_H2_OPT=1")).resolve("bundle.mv.db");

        assertThatThrownBy(() -> SeedDatabase.open(semicolonFolder, Map.of())).isInstanceOf(SQLException.class)
                .hasMessageContaining(";").hasMessageNotContaining("Unsupported connection setting");
        assertThat(semicolonFolder).doesNotExist();
        assertThatThrownBy(() -> SeedDatabase.open(directory.resolve("bundle;INIT=CREATE.mv.db"), Map.of()))
                .isInstanceOf(SQLException.class).hasMessageContaining(";");
        assertThat(SeedDatabase.hasDelimiterOrControl("a\u001fb")).isTrue();
        assertThat(SeedDatabase.hasDelimiterOrControl("a\u007fb")).isTrue();
        assertThat(SeedDatabase.hasDelimiterOrControl("a;b")).isTrue();
        assertThat(SeedDatabase.hasDelimiterOrControl("safe-path/한글 dir")).isFalse();
        for (String unc : new String[] {"\\\\host\\share\\b.mv.db", "//host/share/b.mv.db", "\\/host/share/b.mv.db",
                "/\\host/share/b.mv.db"}) {
            assertThat(SeedDatabase.isUncOrDevicePrefix(unc)).as(unc).isTrue();
        }
        assertThat(SeedDatabase.isUncOrDevicePrefix("/host/share/b.mv.db")).isFalse();
        assertThat(SeedDatabase.isUncOrDevicePrefix("C:\\seed\\b.mv.db")).isFalse();
        // A file system that keeps a leading double separator (Windows) hands the path on as it is; one that folds it into one
        // separator (POSIX) makes it a local path, which is not a UNC path there.
        for (String text : new String[] {"\\\\example\\share\\bundle.mv.db", "\\/example/share/bundle.mv.db",
                "/\\example/share/bundle.mv.db", "//example/share/bundle.mv.db"}) {
            Path path = Path.of(text);
            if (SeedDatabase.isUncOrDevicePrefix(path.toString())) {
                assertThatThrownBy(() -> SeedDatabase.open(path, Map.of())).as(text).isInstanceOf(SQLException.class)
                        .hasMessageContaining("local file system");
            }
        }
    }
}
