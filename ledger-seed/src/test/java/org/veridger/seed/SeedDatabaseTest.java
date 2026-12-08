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
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** TXD-009: the H2 file of the bundle is opened from a Path without string edits or JDBC URL parameter injection. */
class SeedDatabaseTest {

    @TempDir
    Path directory;

    @Test
    @DisplayName("TXD-009 a bundle file in a directory with a space and a non-ASCII letter is created at that path; invalid names are refused")
    void opensByPath() throws IOException, SQLException {
        Path folder = Files.createDirectories(directory.resolve("seed dir 한글"));
        Path file = folder.resolve("bundle.mv.db");

        try (Connection connection = SeedDatabase.open(file, Map.of())) {
            assertThat(connection.isValid(1)).isTrue();
        }

        assertThat(file).isRegularFile();
        assertThatThrownBy(() -> SeedDatabase.open(folder.resolve("bundle.txt"), Map.of()))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining(".mv.db");
        assertThatThrownBy(() -> SeedDatabase.open(folder.resolve(".mv.db"), Map.of()))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining(".mv.db");
        assertThatThrownBy(() -> SeedDatabase.open(null, Map.of()))
                .isInstanceOf(SQLException.class);
        assertThatThrownBy(() -> SeedDatabase.open(file, null))
                .isInstanceOf(SQLException.class);
    }

    @Test
    @DisplayName("H2 connection options passed via Properties enforce IFEXISTS and ACCESS_MODE_DATA=r")
    void propertiesEnforceReadOnlyAndIfExists() throws IOException, SQLException {
        Path missing = directory.resolve("missing.mv.db");
        assertThatThrownBy(() -> SeedDatabase.open(missing, Map.of("IFEXISTS", "TRUE")))
                .isInstanceOf(SQLException.class);
        assertThat(missing).doesNotExist();

        Path existing = directory.resolve("existing.mv.db");
        try (Connection writable = SeedDatabase.open(existing, Map.of());
                Statement st = writable.createStatement()) {
            st.execute("CREATE TABLE t (id INT)");
        }
        try (Connection readOnly = SeedDatabase.open(existing, Map.of("ACCESS_MODE_DATA", "r", "IFEXISTS", "TRUE"));
                Statement st = readOnly.createStatement()) {
            assertThatThrownBy(() -> st.execute("CREATE TABLE t2 (id INT)"))
                    .isInstanceOf(SQLException.class);
        }
    }

    @Test
    @DisplayName("Paths containing semicolons, control characters, or UNC prefixes are rejected before invoking H2")
    void rejectsSemicolonControlUncAndInvalidOptions() throws IOException {
        Path semicolonDir = Files.createDirectories(directory.resolve("dir;NONEXISTENT_H2_OPT=1"));
        Path semicolonBundle = semicolonDir.resolve("bundle.mv.db");
        assertThatThrownBy(() -> SeedDatabase.open(semicolonBundle, Map.of()))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining(";")
                .hasMessageNotContaining("Unsupported connection setting");
        assertThat(semicolonBundle).doesNotExist();

        Path semicolonFile = directory.resolve("bundle;INIT=CREATE.mv.db");
        assertThatThrownBy(() -> SeedDatabase.open(semicolonFile, Map.of()))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining(";");

        assertThat(SeedDatabase.hasDelimiterOrControl("a\u001fb")).isTrue();
        assertThat(SeedDatabase.hasDelimiterOrControl("a\u007fb")).isTrue();
        assertThat(SeedDatabase.hasDelimiterOrControl("safe-path")).isFalse();
        assertThat(SeedDatabase.isUncOrDevicePrefix("\\\\host\\share\\b.mv.db")).isTrue();
        assertThat(SeedDatabase.isUncOrDevicePrefix("//host/share/b.mv.db")).isTrue();
        assertThat(SeedDatabase.isUncOrDevicePrefix("\\/host/share/b.mv.db")).isTrue();
        assertThat(SeedDatabase.isUncOrDevicePrefix("/\\host/share/b.mv.db")).isTrue();

        Path validFile = directory.resolve("valid.mv.db");
        assertThatThrownBy(() -> SeedDatabase.open(validFile, Map.of("KEY;BAD", "1")))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("invalid H2 connection option");
        assertThatThrownBy(() -> SeedDatabase.open(validFile, Map.of("IFEXISTS", "TRUE;INIT=x")))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("invalid H2 connection option");
        assertThatThrownBy(() -> SeedDatabase.open(validFile, Map.of(" ", "TRUE")))
                .isInstanceOf(SQLException.class);
        assertThatThrownBy(() -> SeedDatabase.open(validFile, Map.of("IFEXISTS", " ")))
                .isInstanceOf(SQLException.class);
        java.util.Map<String, String> nullKey = new java.util.HashMap<>();
        nullKey.put(null, "TRUE");
        assertThatThrownBy(() -> SeedDatabase.open(validFile, nullKey))
                .isInstanceOf(SQLException.class);
        java.util.Map<String, String> nullVal = new java.util.HashMap<>();
        nullVal.put("IFEXISTS", null);
        assertThatThrownBy(() -> SeedDatabase.open(validFile, nullVal))
                .isInstanceOf(SQLException.class);
        assertThatThrownBy(() -> SeedDatabase.open(Path.of("\\\\example\\share\\bundle.mv.db"), Map.of()))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("local file system");
        assertThatThrownBy(() -> SeedDatabase.open(Path.of("\\/example/share/bundle.mv.db"), Map.of()))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("local file system");
        assertThatThrownBy(() -> SeedDatabase.open(Path.of("/\\example/share/bundle.mv.db"), Map.of()))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("local file system");
        // On POSIX, UnixPath collapses leading "//" to "/" at construction time before SeedDatabase.open() runs.
        Path doubleSlash = Path.of("//example/share/bundle.mv.db");
        if (SeedDatabase.isUncOrDevicePrefix(doubleSlash.toString())) {
            assertThatThrownBy(() -> SeedDatabase.open(doubleSlash, Map.of()))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("local file system");
        }
    }
}
