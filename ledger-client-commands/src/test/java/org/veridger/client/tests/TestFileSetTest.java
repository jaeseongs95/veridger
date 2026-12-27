// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.NewTarget;
import org.veridger.commandline.UsageException;
import org.veridger.commandline.testing.Calls;
import org.veridger.testing.DirectoryLinks;

/** The operands of the {@code tests-} commands are held to the rules of a path as a whole, the part with wildcards included. */
@VeridgerKind("UNIT")
class TestFileSetTest {

    @TempDir
    Path tmp;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7680")
    @ParameterizedTest
    @ValueSource(strings = {"C:*.xml", "\\/*.xml", "//*.xml", "//server/share/*.xml", "\\\\?\\C:\\*.xml", "foo/*.xml:stream",
            "foo/CON:*.xml", "foo/NUL .*.xml", "foo/*/NUL"})
    @DisplayName("a glob with a drive-relative, network, device or stream form anywhere in it is refused, not taken for a glob without a match")
    void refusesUnsafeGlobs(String glob) {
        assertThatThrownBy(() -> TestFileSet.expand(Calls.silent(), List.of(glob))).isInstanceOfSatisfying(UsageException.class, refused -> {
            assertThat(refused.code()).isEqualTo(ClientErrorCode.TESTS_NO_FILES);
            assertThat(refused.arguments()).containsExactly(glob);
            assertThat(refused.getCause()).isInstanceOf(InvalidPathException.class);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7681")
    @Test
    @DisplayName("a link that a \"..\" follows is refused, for a glob and for a named file, though the path would leave it again")
    void refusesALinkBeforeAParentStep() throws IOException {
        Path outside = Files.createDirectories(tmp.resolve("outside/inner"));
        Files.writeString(outside.resolveSibling("sibling.xml"), "<testsuite/>", StandardCharsets.UTF_8);
        Path work = Files.createDirectory(tmp.resolve("work"));
        Files.writeString(work.resolve("sibling.xml"), "<testsuite/>", StandardCharsets.UTF_8);
        DirectoryLinks.createDirectoryLink(work.resolve("link"), outside);

        for (String operand : List.of(work + "/link/../*.xml", work + "/link/../sibling.xml")) {
            assertThatThrownBy(() -> TestFileSet.expand(Calls.silent(), List.of(operand))).as(operand)
                    .isInstanceOfSatisfying(UsageException.class, refused -> {
                        assertThat(refused.code()).isEqualTo(ClientErrorCode.TESTS_NO_FILES);
                        assertThat(refused.arguments()).containsExactly(operand);
                        assertThat(refused.getCause()).isInstanceOf(InvalidPathException.class);
                    });
        }
        String behindTheLink = work + "/link/*.xml";
        assertThatThrownBy(() -> TestFileSet.expand(Calls.silent(), List.of(behindTheLink)))
                .isInstanceOfSatisfying(UsageException.class, refused -> {
                    assertThat(refused.arguments()).containsExactly(behindTheLink);
                    assertThat(refused.getCause()).isInstanceOf(IOException.class);
                });
        assertThat(TestFileSet.expand(Calls.silent(), List.of(work + "/../work/*.xml"))).containsExactly(work.resolve("sibling.xml"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8300")
    @Test
    @DisplayName("a glob names more than 10,000 files, each once and sorted")
    void namesEveryFile() throws IOException {
        for (int i = 0; i <= 10_000; i++) {
            Files.createFile(tmp.resolve("TEST-" + i + ".xml"));
        }

        assertThat(TestFileSet.expand(Calls.silent(), List.of(tmp + "/*.xml", tmp + "/TEST-0.xml"))).hasSize(10_001).isSorted();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7682")
    @Test
    @DisplayName("an output file behind a link and \"..\" is refused as an input is")
    void refusesAnOutputBehindALinkAndAParentStep() throws IOException {
        Path outside = Files.createDirectories(tmp.resolve("outside/inner"));
        DirectoryLinks.createDirectoryLink(tmp.resolve("link"), outside);

        assertThatThrownBy(() -> NewTarget.checked(Calls.silent(), tmp + "/link/../out.ndjson"))
                .isInstanceOfSatisfying(UsageException.class,
                        refused -> assertThat(refused.code()).isEqualTo(ErrorCode.TESTS_OUT_INVALID));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7683")
    @Test
    @DisplayName("a glob whose folder is the root of the file system is searched there, not in the current folder")
    void aGlobAtTheRootSearchesTheRoot() {
        Path fileSystemRoot = tmp.toAbsolutePath().getRoot();
        String nothing = fileSystemRoot.toString().replace('\\', '/') + "veridger-no-such-file-*.xml";
        assertThatThrownBy(() -> TestFileSet.expand(Calls.silent(), List.of(nothing))).isInstanceOfSatisfying(UsageException.class, refused -> {
            assertThat(refused.code()).isEqualTo(ClientErrorCode.TESTS_NO_FILES);
            assertThat(refused.getCause()).as("the folder is read, and holds no such file").isNull();
        });
    }
}
