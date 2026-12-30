// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.AbstractList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.testing.BroadAccess;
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
        assertThatIOException().isThrownBy(() -> SafeFileWriter.validatePath(path));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7282")
    @ParameterizedTest
    @ValueSource(strings = { "NUL", "com1.txt", "CON .txt", "LPT1.", "CON. ", "CONIN$", "conout$.ndjson", "COM0", "lpt0.txt",
            "COM¹.ndjson", "LPT³", "NUL:stream", "out.ndjson:hidden", "out.ndjson:$DATA", "dir:stream/out.ndjson",
            "CLOCK$", "clock$.ndjson", "clock$ .ndjson/out.ndjson" })
    @DisplayName("The reserved names of devices and the streams of a file are refused on every system")
    void refusesNames(String name) {
        // built as text: Windows refuses to make a Path of a name with a colon at all ('/' separates on every system)
        assertThatIOException().isThrownBy(() -> SafeFileWriter.validatePath(tmp + "/" + name));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7283")
    @Test
    @DisplayName("A path that a person gives is refused or taken as the shared contract vectors say, and is never trimmed")
    void givenPaths() throws IOException {
        JsonNode paths = ContractVectors.of("givenPaths");
        for (String refused : ContractVectors.texts(paths.required("refused"))) {
            assertThatIOException().as("refused: %s", refused).isThrownBy(() -> SafeFileWriter.validatePath(refused));
        }
        for (String accepted : ContractVectors.texts(paths.required("accepted"))) {
            assertThat(SafeFileWriter.validatePath(accepted)).as(accepted).isEqualTo(Path.of(accepted).toAbsolutePath());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7344")
    @ParameterizedTest
    @ValueSource(strings = { "1:/out.ndjson", "$:/out.ndjson", "@:\\out.ndjson" })
    @DisplayName("A colon behind anything but a letter names no drive")
    void onlyALetterNamesADrive(String given) {
        assertThatIOException().isThrownBy(() -> SafeFileWriter.validatePath(given))
                .withMessageContaining("alternate data streams");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7345")
    @ParameterizedTest
    @ValueSource(ints = { 0x061C, 0x200E, 0x200F, 0x202A, 0x202B, 0x202C, 0x202D, 0x202E, 0x2066, 0x2067, 0x2068, 0x2069 })
    @DisplayName("A character that changes the direction of text is refused wherever it stands")
    void refusesDirectionControls(int control) {
        String mark = Character.toString(control);
        for (String name : List.of(mark + "out.ndjson", "out" + mark + "nosjdn.txt", "out.ndjson" + mark, mark + "/out.ndjson")) {
            assertThatIOException().isThrownBy(() -> SafeFileWriter.validatePath(tmp + "/" + name))
                    .withMessageContaining("text direction control");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7346")
    @Test
    @DisplayName("A plain name and a step back out of a real folder are taken")
    void takesPlainPaths() throws IOException {
        Files.createDirectory(tmp.resolve("nested"));
        assertThat(SafeFileWriter.validatePath(tmp.resolve("COM10.ndjson").toString())).hasFileName("COM10.ndjson");
        assertThat(SafeFileWriter.validatePath(tmp.resolve("nested/../plain.ndjson").toString()))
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
                .isThrownBy(() -> SafeFileWriter.validatePath(link + "/../stepped.ndjson"))
                .withMessageContaining("step back out");
        assertThatIOException().isThrownBy(() -> SafeFileWriter.validatePath(file + "/../stepped.ndjson"))
                .withMessageContaining("step back out of a file");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7348")
    @Test
    @DisplayName("A failed write keeps its own exception, leaves the temporary file and names it")
    void keepsThePrimaryFailure() throws IOException {
        Path out = tmp.resolve("results.ndjson");
        IOException primary = new IOException("primary atomic move failed");

        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(out.toString(), List.of("x"), (_, _) -> {
            throw primary;
        })).isSameAs(primary);

        assertThat(out).doesNotExist();
        assertNamesWhatIsLeft(primary, fileIn(tmp));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8109")
    @Test
    @DisplayName("A folder that a link replaces while the lines are written gets no output, and neither the file of the same name behind the link nor the way to the temporary file is lost")
    void aFolderReplacedDuringTheWriteIsNotFollowed() throws IOException {
        Path out = Files.createDirectory(tmp.resolve("out"));
        AtomicReference<@Nullable String> name = new AtomicReference<>();
        List<String> lines = new AbstractList<>() {
            @Override
            public String get(int index) {
                name.set(replacedByALink(out));
                return "x";
            }

            @Override
            public int size() {
                return 1;
            }
        };

        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(out.resolve("results.ndjson").toString(), lines))
                .isInstanceOf(IOException.class).hasMessageContaining("refusing to traverse")
                .satisfies(refused -> assertLeft(out.resolve(Objects.requireNonNull(name.get())), refused));
        assertThat(tmp.resolve("outside")).as("only the file that was there").isDirectoryNotContaining("glob:**/results.ndjson");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8110")
    @Test
    @DisplayName("When a link replaces the folder of a failed write, the file of the same name behind the link stays, and the failure names the temporary file that is left")
    void theCleaningDoesNotFollowAReplacedFolder() throws IOException {
        Path out = Files.createDirectory(tmp.resolve("out"));
        AtomicReference<@Nullable String> name = new AtomicReference<>();
        IOException primary = new IOException("the move failed");

        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(out.resolve("results.ndjson").toString(), List.of("x"),
                (_, _) -> {
                    name.set(replacedByALink(out));
                    throw primary;
                })).isSameAs(primary)
                .satisfies(failed -> assertLeft(out.resolve(Objects.requireNonNull(name.get())), failed));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8145")
    @Test
    @DisplayName("When another folder replaces the folder of a failed write, the file of the same name in it stays, and the failure names the temporary file that is left")
    void theCleaningLeavesAFileOfAnotherFolder() throws IOException {
        Path out = Files.createDirectory(tmp.resolve("out"));
        Path aside = tmp.resolve("aside");
        IOException primary = new IOException("the move failed");

        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(out.resolve("results.ndjson").toString(), List.of("x"),
                (temporary, _) -> {
                    FileTime made = Files.readAttributes(temporary, BasicFileAttributes.class).creationTime();
                    Files.move(out, aside);
                    Files.createDirectory(out);
                    Files.writeString(temporary, "of someone else");
                    // made within the same tick of the clock, as files made one after the other often are
                    Files.setAttribute(temporary, "basic:creationTime", made);
                    throw primary;
                })).isSameAs(primary);

        assertThat(fileIn(out)).hasContent("of someone else");
        assertThat(fileIn(aside)).hasContent("x");
        assertThat(primary.getSuppressed()).singleElement().satisfies(
                left -> assertThat(left).hasMessageContaining(fileIn(out).toString()).hasMessageContaining("not removed"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8433")
    @Test
    @DisplayName("No second name is left after a written file, a failed write or a temporary file that is gone")
    void noSecondNameIsLeft() throws IOException {
        Path out = Files.createDirectory(tmp.resolve("out"));
        Path results = out.resolve("results.ndjson");
        IOException primary = new IOException("the move failed");

        SafeFileWriter.writeLinesAtomically(results.toString(), List.of("x"));
        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(results.toString(), List.of("x"), (_, _) -> {
            throw primary;
        })).isSameAs(primary);
        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(results.toString(), List.of("x"), (temporary, _) -> {
            Files.delete(temporary);
            throw new IOException("the temporary file is gone");
        })).hasMessage("the temporary file is gone");

        try (Stream<Path> files = Files.list(out)) {
            assertThat(files.filter(file -> file.getFileName().toString().endsWith(".id"))).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8434")
    @Test
    @DisplayName("A link that takes the place of the temporary file is not removed, and neither is what it leads to")
    void aLinkAtTheTemporaryFileRemovesNothingElse() throws IOException {
        assumeLinks();
        Path out = Files.createDirectory(tmp.resolve("out"));
        Path victim = Files.writeString(tmp.resolve("victim"), "of someone else");
        IOException primary = new IOException("the move failed");

        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(out.resolve("results.ndjson").toString(), List.of("x"),
                (temporary, _) -> {
                    Files.delete(temporary);
                    Files.createSymbolicLink(temporary, victim);
                    throw primary;
                })).isSameAs(primary);

        assertThat(victim).hasContent("of someone else");
        try (Stream<Path> files = Files.list(out)) {
            Path link = files.findFirst().orElseThrow();
            assertThat(link).isSymbolicLink();
            assertNamesWhatIsLeft(primary, link);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8435")
    @Test
    @DisplayName("A link in the place of the second name does not make a file at the temporary path the one that was written")
    void aLinkAtTheSecondNameTellsNothing() throws IOException {
        assumeLinks();
        Path out = Files.createDirectory(tmp.resolve("out"));
        Path victim = Files.writeString(tmp.resolve("victim"), "of someone else");
        AtomicReference<@Nullable Path> temporaryPath = new AtomicReference<>();
        IOException primary = new IOException("the move failed");

        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(out.resolve("results.ndjson").toString(), List.of("x"),
                (temporary, _) -> {
                    temporaryPath.set(temporary);
                    Path second = temporary.resolveSibling(temporary.getFileName() + ".id");
                    Files.delete(temporary);
                    Files.move(victim, temporary);
                    Files.deleteIfExists(second);
                    Files.createSymbolicLink(second, temporary);
                    throw primary;
                })).isSameAs(primary);

        assertThat(Objects.requireNonNull(temporaryPath.get())).hasContent("of someone else");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8436")
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("A file or a link that takes the place of the written file right after the move fails the write")
    void aSwapAfterTheMoveIsTold(boolean linked) throws IOException {
        if (linked) {
            assumeLinks();
        }
        Path out = Files.createDirectory(tmp.resolve("out"));
        Path aside = tmp.resolve("aside");

        assertThatIOException().isThrownBy(() -> SafeFileWriter.writeLinesAtomically(out.resolve("results.ndjson").toString(),
                List.of("x"), (temporary, target) -> {
                    Files.move(temporary, target);
                    Files.move(target, aside);
                    if (linked) {
                        Files.createSymbolicLink(target, aside);
                    } else {
                        Files.writeString(target, "of someone else");
                    }
                })).withMessageContaining("replaced after it was moved");

        try (Stream<Path> files = Files.list(out)) {
            assertThat(files).as("no second name is left").containsExactly(out.resolve("results.ndjson"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8437")
    @Test
    @DisplayName("Another file of the name of the temporary file stays, and nothing is left beside it")
    void aForeignFileOfTheSameNameStays() throws IOException {
        Path out = Files.createDirectory(tmp.resolve("out"));
        AtomicReference<@Nullable Path> temporaryPath = new AtomicReference<>();
        IOException primary = new IOException("the move failed");

        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(out.resolve("results.ndjson").toString(), List.of("x"),
                (temporary, _) -> {
                    temporaryPath.set(temporary);
                    Files.move(temporary, tmp.resolve("aside"));
                    Files.writeString(temporary, "of someone else");
                    throw primary;
                })).isSameAs(primary);

        Path left = Objects.requireNonNull(temporaryPath.get());
        assertThat(left).hasContent("of someone else");
        try (Stream<Path> files = Files.list(out)) {
            assertThat(files).containsExactly(left);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8623")
    @Test
    @DisplayName("When a link or a junction replaces the folder right after the move, the write fails and a file of the name of the second name behind it stays")
    void nothingIsRemovedBehindAFolderReplacedAfterTheMove() throws IOException {
        Path out = Files.createDirectory(tmp.resolve("out"));
        Path outside = Files.createDirectory(tmp.resolve("outside"));
        AtomicReference<@Nullable Path> victim = new AtomicReference<>();

        assertThatIOException().isThrownBy(() -> SafeFileWriter.writeLinesAtomically(out.resolve("results.ndjson").toString(),
                List.of("x"), (temporary, target) -> {
                    Files.move(temporary, target);
                    victim.set(Files.writeString(outside.resolve(temporary.getFileName() + ".id"), "of someone else"));
                    Files.move(out, tmp.resolve("aside"));
                    DirectoryLinks.createDirectoryLink(out, outside);
                })).withMessageContaining("folder was replaced");

        assertThat(Objects.requireNonNull(victim.get())).hasContent("of someone else");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8624")
    @Test
    @DisplayName("When a link or a junction replaces the folder of a failed write, a file of the name of the second name behind "
            + "it stays")
    void nothingIsRemovedBehindAFolderReplacedBeforeTheFailure() throws IOException {
        Path out = Files.createDirectory(tmp.resolve("out"));
        Path outside = Files.createDirectory(tmp.resolve("outside"));
        AtomicReference<@Nullable Path> victim = new AtomicReference<>();
        IOException primary = new IOException("the move failed");

        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(out.resolve("results.ndjson").toString(), List.of("x"),
                (temporary, _) -> {
                    victim.set(Files.writeString(outside.resolve(temporary.getFileName() + ".id"), "of someone else"));
                    Files.delete(temporary);
                    Files.move(out, tmp.resolve("aside"));
                    DirectoryLinks.createDirectoryLink(out, outside);
                    throw primary;
                })).isSameAs(primary);

        assertThat(Objects.requireNonNull(victim.get())).hasContent("of someone else");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8625")
    @Test
    @DisplayName("A link or a junction to the folder itself in its place right after the move fails the write")
    void aLinkToTheSameFolderIsStillALink() throws IOException {
        Path out = Files.createDirectory(tmp.resolve("out"));
        Path aside = tmp.resolve("aside");

        assertThatIOException().isThrownBy(() -> SafeFileWriter.writeLinesAtomically(out.resolve("results.ndjson").toString(),
                List.of("x"), (temporary, target) -> {
                    Files.move(temporary, target);
                    Files.move(out, aside);
                    DirectoryLinks.createDirectoryLink(out, aside);
                })).withMessageContaining("folder was replaced");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8626")
    @Test
    @DisplayName("Another file that takes the place of the second name is not removed")
    void aForeignFileAtTheSecondNameStays() throws IOException {
        Path out = Files.createDirectory(tmp.resolve("out"));
        AtomicReference<@Nullable Path> foreign = new AtomicReference<>();
        IOException primary = new IOException("the move failed");

        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(out.resolve("results.ndjson").toString(), List.of("x"),
                (temporary, _) -> {
                    Path second = temporary.resolveSibling(temporary.getFileName() + ".id");
                    Files.deleteIfExists(second);
                    // NTFS gives a file that takes a name removed just before the time of making of the file that had it
                    Files.writeString(second, "of someone else");
                    foreign.set(second);
                    throw primary;
                })).isSameAs(primary);

        assertThat(Objects.requireNonNull(foreign.get())).hasContent("of someone else");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8689")
    @Test
    @DisplayName("A written file whose time of making changes with the move, as NTFS gives it the time of a file of that name removed shortly before, is written without a failure and leaves no second name")
    void aTimeOfMakingThatChangesWithTheMoveIsNotAnotherFile() throws IOException {
        Path out = Files.createDirectory(tmp.resolve("out"));
        Path results = out.resolve("results.ndjson");

        SafeFileWriter.writeLinesAtomically(results.toString(), List.of("x"), (temporary, target) -> {
            Files.move(temporary, target);
            Files.setAttribute(target, "basic:creationTime", FileTime.fromMillis(0));
        });

        assertThat(results).hasContent("x");
        try (Stream<Path> files = Files.list(out)) {
            assertThat(files).containsExactly(results);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8694")
    @Test
    @DisplayName("After a failed write whose folder another folder replaced, a file beside the temporary name with the same time "
            + "of making stays, and the failure names the temporary file")
    void aFileBesideInAReplacedFolderStays() throws IOException {
        Path out = Files.createDirectory(tmp.resolve("out"));
        Path aside = tmp.resolve("aside");
        AtomicReference<@Nullable Path> temporaryPath = new AtomicReference<>();
        IOException primary = new IOException("the move failed");

        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(out.resolve("results.ndjson").toString(), List.of("x"),
                (temporary, _) -> {
                    temporaryPath.set(temporary);
                    Files.move(out, aside);
                    Files.createDirectory(out);
                    foreignOfTheSameTime(aside.resolve(temporary.getFileName()), beside(temporary));
                    throw primary;
                })).isSameAs(primary);

        Path temporary = Objects.requireNonNull(temporaryPath.get());
        assertThat(beside(temporary)).hasContent("of someone else");
        assertThat(aside.resolve(temporary.getFileName())).hasContent("x");
        assertNamesWhatIsLeft(primary, temporary);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8695")
    @Test
    @DisplayName("A failed move removes neither the temporary file nor a file beside it with the same time of making, and names "
            + "the temporary file")
    void aFileBesideWithTheSameTimeStays() throws IOException {
        Path out = Files.createDirectory(tmp.resolve("out"));
        AtomicReference<@Nullable Path> temporaryPath = new AtomicReference<>();
        IOException primary = new IOException("the move failed");

        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(out.resolve("results.ndjson").toString(), List.of("x"),
                (temporary, _) -> {
                    temporaryPath.set(temporary);
                    Files.deleteIfExists(beside(temporary));
                    foreignOfTheSameTime(temporary, beside(temporary));
                    throw primary;
                })).isSameAs(primary);

        Path temporary = Objects.requireNonNull(temporaryPath.get());
        assertThat(temporary).hasContent("x");
        assertThat(beside(temporary)).hasContent("of someone else");
        assertNamesWhatIsLeft(primary, temporary);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8696")
    @Test
    @DisplayName("An empty folder beside the temporary file or in its place is never removed")
    void anEmptyFolderIsNeverRemoved() throws IOException {
        Path out = Files.createDirectory(tmp.resolve("out"));
        AtomicReference<@Nullable Path> temporaryPath = new AtomicReference<>();
        IOException primary = new IOException("the move failed");

        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(out.resolve("results.ndjson").toString(), List.of("x"),
                (temporary, _) -> {
                    temporaryPath.set(temporary);
                    Files.deleteIfExists(beside(temporary));
                    Files.createDirectory(beside(temporary));
                    Files.delete(temporary);
                    Files.createDirectory(temporary);
                    throw primary;
                })).isSameAs(primary);

        Path temporary = Objects.requireNonNull(temporaryPath.get());
        assertThat(temporary).isDirectory();
        assertThat(beside(temporary)).isDirectory();
        assertNamesWhatIsLeft(primary, temporary);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8697")
    @Test
    @DisplayName("A file with the time of making of the written file that appears beside it right after the move stays")
    void aFileBesideAfterTheMoveStays() throws IOException {
        Path out = Files.createDirectory(tmp.resolve("out"));
        Path results = out.resolve("results.ndjson");
        AtomicReference<@Nullable Path> foreign = new AtomicReference<>();

        SafeFileWriter.writeLinesAtomically(results.toString(), List.of("x"), (temporary, target) -> {
            Files.move(temporary, target);
            Files.deleteIfExists(beside(temporary));
            foreign.set(foreignOfTheSameTime(target, beside(temporary)));
        });

        assertThat(results).hasContent("x");
        assertThat(Objects.requireNonNull(foreign.get())).hasContent("of someone else");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8698")
    @Test
    @DisplayName("A file with the very bytes of the result that took the place of the temporary file stays after a failed move")
    void aFileOfTheSameBytesStays() throws IOException {
        Path out = Files.createDirectory(tmp.resolve("out"));
        AtomicReference<@Nullable Path> temporaryPath = new AtomicReference<>();
        IOException primary = new IOException("the move failed");

        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(out.resolve("results.ndjson").toString(), List.of("x"),
                (temporary, _) -> {
                    temporaryPath.set(temporary);
                    Path other = Files.writeString(tmp.resolve("other"), "x\n");
                    Files.move(other, temporary, StandardCopyOption.REPLACE_EXISTING);
                    throw primary;
                })).isSameAs(primary);

        Path temporary = Objects.requireNonNull(temporaryPath.get());
        assertThat(temporary).hasContent("x");
        assertNamesWhatIsLeft(primary, temporary);
    }

    /** The path beside {@code temporary} at which the writer once kept a second name of its file. */
    private static Path beside(Path temporary) {
        return temporary.resolveSibling(temporary.getFileName() + ".id");
    }

    /** A file of someone else at {@code at} that has the time of making of {@code source}, as a copy with its attributes does. */
    private static Path foreignOfTheSameTime(Path source, Path at) throws IOException {
        Files.copy(source, at, StandardCopyOption.COPY_ATTRIBUTES);
        return Files.writeString(at, "of someone else");
    }

    /** The failure names the temporary file that the failed write left. */
    private static void assertNamesWhatIsLeft(Throwable failure, Path temporary) {
        assertThat(failure.getSuppressed()).singleElement().satisfies(
                left -> assertThat(left).hasMessageContaining(temporary.toString()).hasMessageContaining("not removed"));
    }

    /** Skips where this process cannot make a symbolic link; asked before a lambda, in which an assumption would be a failure. */
    private void assumeLinks() {
        assumeTrue(BroadAccess.link(tmp.resolve("probe"), tmp.resolve("nothing")), "no symbolic links on this host");
    }

    /**
     * Puts the temporary file of the folder aside and a link in the place of the folder; behind the link is a file of the same name.
     * The file goes first, for Windows does not rename a folder in which a file is open. Answers the name of the file.
     */
    private String replacedByALink(Path folder) {
        try {
            Path temporary = fileIn(folder);
            String name = temporary.getFileName().toString();
            Files.move(temporary, Files.createDirectory(tmp.resolve("aside")).resolve(name));
            Path outside = Files.createDirectory(tmp.resolve("outside"));
            Files.writeString(outside.resolve(name), "of someone else");
            Files.move(folder, tmp.resolve("emptied"));
            DirectoryLinks.createDirectoryLink(folder, outside);
            return name;
        } catch (IOException failed) {
            throw new UncheckedIOException(failed);
        }
    }

    /** The temporary file in the folder. */
    private static Path fileIn(Path folder) throws IOException {
        try (Stream<Path> files = Files.list(folder)) {
            return files.filter(file -> file.getFileName().toString().endsWith(".tmp")).findFirst().orElseThrow();
        }
    }

    private void assertLeft(Path temporary, Throwable failure) {
        assertThat(tmp.resolve("outside").resolve(temporary.getFileName())).hasContent("of someone else");
        assertThat(tmp.resolve("aside").resolve(temporary.getFileName())).hasContent("x");
        assertThat(failure.getSuppressed()).singleElement().satisfies(
                left -> assertThat(left).hasMessageContaining(temporary.toString()).hasMessageContaining("not removed"));
    }
}
