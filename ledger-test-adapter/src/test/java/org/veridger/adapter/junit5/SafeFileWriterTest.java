// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.testing.DirectoryLinks;
import tools.jackson.databind.JsonNode;

@VeridgerKind("UNIT")
class SafeFileWriterTest {

    @TempDir
    Path tmp;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7280")
    @Test
    @DisplayName("The lines are written with LF ends into new folders and replace an earlier file")
    void writesAndReplaces() throws IOException {
        Path out = tmp.resolve("nested/sub/results.ndjson");

        SafeFileWriter.writeLinesAtomically(out.toString(), List.of("first", "second"));
        assertThat(Files.readString(out)).isEqualTo("first\nsecond\n");

        SafeFileWriter.writeLinesAtomically(out.toString(), List.of("third"));
        assertThat(Files.readString(out)).isEqualTo("third\n");
        try (var files = Files.list(out.getParent())) {
            assertThat(files).as("no temporary file is left").containsExactly(out);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7281")
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = { "", "   ", "a\0b.ndjson", "\\\\host\\share\\out.ndjson", "\\/host/share/out.ndjson",
            "/\\host/share/out.ndjson", "//host/share/out.ndjson", "\\\\?\\C:\\out.ndjson", "\\??\\C:\\out.ndjson",
            "/??/UNC/host/share/out.ndjson", "C:relative.ndjson", "C:", "/" })
    @DisplayName("A path that is missing, relative to a drive, on another host or a device is refused")
    void refusesPaths(@Nullable String path) {
        assertThatIOException().isThrownBy(() -> SafeFileWriter.validateOutputPath(path));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7282")
    @ParameterizedTest
    @ValueSource(strings = { "NUL", "com1.txt", "CON .txt", "LPT1.", "CON. ", "CONIN$", "conout$.ndjson", "COM0", "lpt0.txt",
            "COM¹.ndjson", "LPT³", "NUL:stream", "out.ndjson:hidden", "out.ndjson:$DATA", "dir:stream/out.ndjson",
            "CLOCK$", "clock$.ndjson", "clock$ .ndjson/out.ndjson" })
    @DisplayName("The reserved names of devices and the streams of a file are refused on every system")
    void refusesNames(String name) {
        // built as text: Windows refuses to make a Path of a name with a colon at all ('/' separates on every system)
        assertThatIOException().isThrownBy(() -> SafeFileWriter.validateOutputPath(tmp + "/" + name));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7283")
    @Test
    @DisplayName("A path that a person gives is refused or taken as the shared contract vectors say, and is never trimmed")
    void givenPaths() throws IOException {
        JsonNode paths = ContractVectors.of("givenPaths");
        for (String refused : ContractVectors.texts(paths.required("refused"))) {
            assertThatIOException().as("refused: %s", refused).isThrownBy(() -> SafeFileWriter.validateOutputPath(refused));
        }
        for (String accepted : ContractVectors.texts(paths.required("accepted"))) {
            assertThat(SafeFileWriter.validateOutputPath(accepted)).as(accepted).isEqualTo(Path.of(accepted).toAbsolutePath());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7344")
    @ParameterizedTest
    @ValueSource(strings = { "1:/out.ndjson", "$:/out.ndjson", "@:\\out.ndjson" })
    @DisplayName("A colon behind anything but a letter names no drive")
    void onlyALetterNamesADrive(String given) {
        assertThatIOException().isThrownBy(() -> SafeFileWriter.validateOutputPath(given))
                .withMessageContaining("alternate data streams");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7345")
    @ParameterizedTest
    @ValueSource(ints = { 0x061C, 0x200E, 0x200F, 0x202A, 0x202B, 0x202C, 0x202D, 0x202E, 0x2066, 0x2067, 0x2068, 0x2069 })
    @DisplayName("A character that changes the direction of text is refused wherever it stands")
    void refusesDirectionControls(int control) {
        String mark = Character.toString(control);
        for (String name : List.of(mark + "out.ndjson", "out" + mark + "nosjdn.txt", "out.ndjson" + mark, mark + "/out.ndjson")) {
            assertThatIOException().isThrownBy(() -> SafeFileWriter.validateOutputPath(tmp + "/" + name))
                    .withMessageContaining("text direction control");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7346")
    @Test
    @DisplayName("A plain name and a step back out of a real folder are taken")
    void takesPlainPaths() throws IOException {
        Files.createDirectory(tmp.resolve("nested"));
        assertThat(SafeFileWriter.validateOutputPath(tmp.resolve("COM10.ndjson").toString())).hasFileName("COM10.ndjson");
        assertThat(SafeFileWriter.validateOutputPath(tmp.resolve("nested/../plain.ndjson").toString()))
                .isEqualTo(tmp.resolve("plain.ndjson").toAbsolutePath().normalize());
        assertThat(SafeFileWriter.isReservedWindowsName("normal.ndjson")).isFalse();
        assertThat(SafeFileWriter.isDriveRelativePath("C:/abs.ndjson")).isFalse();
        assertThat(SafeFileWriter.isDriveRelativePath("1:notdrive")).isFalse();
        assertThat(SafeFileWriter.isUncOrDevicePath("/a")).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7347")
    @Test
    @DisplayName("Nothing is written into a folder, below a file or through a link")
    void refusesFoldersFilesAndLinks() throws IOException {
        assertThatIOException().isThrownBy(() -> SafeFileWriter.writeLinesAtomically(tmp.toString(), List.of("x")));
        Path file = Files.writeString(tmp.resolve("not-a-dir"), "x");
        assertThatIOException().isThrownBy(
                () -> SafeFileWriter.writeLinesAtomically(file.resolve("child.ndjson").toString(), List.of("x")));

        Path real = Files.createDirectory(tmp.resolve("real"));
        Path link = tmp.resolve("link");
        DirectoryLinks.createDirectoryLink(link, real);
        assertThatIOException().isThrownBy(() -> SafeFileWriter.writeLinesAtomically(link.toString(), List.of("x")));
        assertThatIOException().isThrownBy(
                () -> SafeFileWriter.writeLinesAtomically(link.resolve("escaped.ndjson").toString(), List.of("x")));
        assertThat(real).isEmptyDirectory();

        assertThatIOException().as("the normalized path holds no link")
                .isThrownBy(() -> SafeFileWriter.validateOutputPath(link + "/../stepped.ndjson"))
                .withMessageContaining("step back out");
        assertThatIOException().isThrownBy(() -> SafeFileWriter.validateOutputPath(file + "/../stepped.ndjson"))
                .withMessageContaining("step back out of a file");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7348")
    @Test
    @DisplayName("A failed write keeps its own exception and carries the failure to remove the temporary file")
    void keepsThePrimaryFailure() {
        Path out = tmp.resolve("results.ndjson");
        IOException primary = new IOException("primary atomic move failed");
        IOException cleanup = new IOException("cleanup temp delete failed");
        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(out.toString(), List.of("x"), (_, _) -> {
            throw primary;
        }, temp -> {
            Files.deleteIfExists(temp);
            throw cleanup;
        })).isSameAs(primary).satisfies(thrown -> assertThat(thrown.getSuppressed()).containsExactly(cleanup));
        assertThat(out).doesNotExist();
    }
}
