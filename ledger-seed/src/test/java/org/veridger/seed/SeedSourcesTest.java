// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.seed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;

/**
 * SET-005: the two text files the seed bundle is built from. A good file reads as it is written; a bad line is refused with the name
 * of the file, the number of the line and the reason, so a bundle is never made from a half-valid source.
 */
class SeedSourcesTest {

    private static final String HEADER = "code\tname_ko\tname_en\tdescription_ko\tdescription_en";
    private static final String GOOD = "AAA\t첫째\tFirst\t설명\tDescription";

    @TempDir
    Path directory;

    private Path categories(String content) throws IOException {
        return Files.writeString(directory.resolve(SeedSources.CATEGORIES), content, StandardCharsets.UTF_8);
    }

    private Path defaults(String content) throws IOException {
        return Files.writeString(directory.resolve(SeedSources.DEFAULTS_FILE), content, StandardCharsets.UTF_8);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.seed.SeedSourcesBoundaryTest.codesSkipBlankLinesAndAcceptExactMaxLengths()")
    @DisplayName("SET-005 the codes are read in file order as issue categories with the sort order 10, 20, ...; blank lines are "
            + "skipped and a code of 32, a name of 200 and a description of 500 characters are accepted")
    void categoriesReadInFileOrder() throws IOException {
        String code = "A" + "b".repeat(31);
        String nameKo = "가".repeat(200);
        String nameEn = "n".repeat(200);
        String descriptionKo = "설".repeat(500);
        String descriptionEn = "d".repeat(500);
        Path file = categories(String.join("\n", HEADER, "", "   ",
                String.join("\t", code, nameKo, nameEn, descriptionKo, descriptionEn), "\t", "SECOND_1\t둘째\tSecond\t설명 둘\tTwo", ""));

        assertThat(SeedSources.codes(file)).containsExactly(
                new SeedCode("ISSUE_CATEGORY", code, nameKo, nameEn, descriptionKo, descriptionEn, 10, "ACTIVE"),
                new SeedCode("ISSUE_CATEGORY", "SECOND_1", "둘째", "Second", "설명 둘", "Two", 20, "ACTIVE"));
    }

    static Stream<Arguments> badCategoryFiles() {
        String name = "n".repeat(200);
        String description = "d".repeat(500);
        return Stream.of(
                Arguments.of("", 1, "header"),
                Arguments.of("code\tname\n" + GOOD, 1, "header"),
                Arguments.of(HEADER, 1, "no code"),
                Arguments.of(HEADER + "\n\n   \n", 1, "no code"),
                Arguments.of(HEADER + "\nAAA\t첫째\tFirst\t설명", 2, "found 4"),
                Arguments.of(HEADER + "\n" + GOOD + "\textra", 2, "found 6"),
                Arguments.of(HEADER + "\nAAA\t\tFirst\t설명\tDescription", 2, "empty"),
                Arguments.of(HEADER + "\nAAA\t 첫째\tFirst\t설명\tDescription", 2, "white space"),
                Arguments.of(HEADER + "\nAAA\t첫째\tFirst\t설명\tDescription ", 2, "white space"),
                Arguments.of(HEADER + "\n1AA\t첫째\tFirst\t설명\tDescription", 2, "code must be"),
                Arguments.of(HEADER + "\nA-A\t첫째\tFirst\t설명\tDescription", 2, "code must be"),
                Arguments.of(HEADER + "\n" + "A".repeat(33) + "\t첫째\tFirst\t설명\tDescription", 2, "code must be"),
                Arguments.of(HEADER + "\nAAA\t" + name + "n\tFirst\t설명\tDescription", 2, "longer than 200"),
                Arguments.of(HEADER + "\nAAA\t" + name + "\t" + name + "n\t설명\tDescription", 2, "longer than 200"),
                Arguments.of(HEADER + "\nAAA\t" + name + "\t" + name + "\t" + description + "d\tDescription", 2, "longer than 500"),
                Arguments.of(HEADER + "\nAAA\t" + name + "\t" + name + "\t" + description + "\t" + description + "d", 2,
                        "longer than 500"),
                Arguments.of(HEADER + "\nAAA\t첫\u001f째\tFirst\t설명\tDescription", 2, "control character"),
                Arguments.of(HEADER + "\nAAA\t첫째\tFi\u0007rst\t설명\tDescription", 2, "control character"),
                Arguments.of(HEADER + "\nAAA\t첫째\tFirst\t설\u007f명\tDescription", 2, "control character"),
                Arguments.of(HEADER + "\nAAA\t첫째\tFirst\t설명\tDe\u001fscription", 2, "control character"),
                Arguments.of(HEADER + "\n" + GOOD + "\n\n" + GOOD, 4, "twice"));
    }

    @ParameterizedTest
    @MethodSource("badCategoryFiles")
    @VeridgerCase(testRef = "org.veridger.seed.SeedSourcesBoundaryTest.codesRejectInvalidBoundaryInputs(String, String, String)")
    @DisplayName("SET-005 a bad category file (header, no code, column count, empty or padded cell, code format, length, control "
            + "character, a code twice) is refused with the file, the line and the reason")
    void badCategoryFileIsRefused(String content, int line, String reason) throws IOException {
        Path file = categories(content);

        assertThatThrownBy(() -> SeedSources.codes(file)).isInstanceOf(SeedUnavailableException.class)
                .hasMessageStartingWith(SeedSources.CATEGORIES + ":" + line + ": ").hasMessageContaining(reason);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.seed.SeedSourcesBoundaryTest.defaultsSkipBlankLinesAndAcceptExactMaxLengths()")
    @DisplayName("SET-005 the defaults are read in file order and cannot be changed; blank and comment lines are skipped and a name of "
            + "64 and a value of 200 characters are accepted")
    void defaultsReadInFileOrder() throws IOException {
        String name = "a" + "b-9".repeat(21);
        String value = "v".repeat(200);
        Path file = defaults(String.join("\n", "", "# the defaults", "   ", "mcp-port=9000", name + "=" + value, "", "admin-port=a=b"));

        Map<String, String> read = SeedSources.defaults(file);

        assertThat(read).containsExactly(Map.entry("mcp-port", "9000"), Map.entry(name, value), Map.entry("admin-port", "a=b"));
        assertThatThrownBy(() -> read.put("other", "1")).isInstanceOf(UnsupportedOperationException.class);
    }

    static Stream<Arguments> badDefaultsFiles() {
        return Stream.of(
                Arguments.of("", 1, "no default"),
                Arguments.of("\n   \n# only a comment\n", 1, "no default"),
                Arguments.of("instance-name", 1, "name=value"),
                Arguments.of("=demo", 1, "name must be"),
                Arguments.of("instance name=demo", 1, "name must be"),
                Arguments.of("Instance-name=demo", 1, "name must be"),
                Arguments.of("1port=9000", 1, "name must be"),
                Arguments.of("a".repeat(65) + "=demo", 1, "name must be"),
                Arguments.of("instance-name=", 1, "empty"),
                Arguments.of("instance-name= demo", 1, "white space"),
                Arguments.of("instance-name=demo ", 1, "white space"),
                Arguments.of("instance-name=" + "v".repeat(201), 1, "longer than 200"),
                Arguments.of("instance-name=de\u0007mo", 1, "control character"),
                Arguments.of("instance-name=de\tmo", 1, "control character"),
                Arguments.of("# first\ninstance-name=demo\ninstance-name=other", 3, "twice"));
    }

    @ParameterizedTest
    @MethodSource("badDefaultsFiles")
    @VeridgerCase(testRef = "org.veridger.seed.SeedSourcesBoundaryTest.defaultsRejectInvalidBoundaryInputs(String, String, String)")
    @DisplayName("SET-005 a bad defaults file (no default, no '=', name format, empty, padded, long or controlled value, a name twice) "
            + "is refused with the file, the line and the reason")
    void badDefaultsFileIsRefused(String content, int line, String reason) throws IOException {
        Path file = defaults(content);

        assertThatThrownBy(() -> SeedSources.defaults(file)).isInstanceOf(SeedUnavailableException.class)
                .hasMessageStartingWith(SeedSources.DEFAULTS_FILE + ":" + line + ": ").hasMessageContaining(reason);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.seed.SeedSourcesBoundaryTest.malformedUtf8SourcesFailWithSeedUnavailableException()")
    @DisplayName("SET-005 a source that is not UTF-8 text, or that is missing, is refused with a message that names the file")
    void unreadableSourceIsRefused() throws IOException {
        byte[] notUtf8 = {(byte) 0xFF, (byte) 0xFE, (byte) 0xFD};
        Path categories = Files.write(directory.resolve(SeedSources.CATEGORIES), notUtf8);
        Path defaults = Files.write(directory.resolve(SeedSources.DEFAULTS_FILE), notUtf8);
        Path missing = directory.resolve("absent").resolve(SeedSources.CATEGORIES);

        assertThatThrownBy(() -> SeedSources.codes(categories)).isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining(categories.toString()).hasMessageContaining("UTF-8");
        assertThatThrownBy(() -> SeedSources.defaults(defaults)).isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining(defaults.toString()).hasMessageContaining("UTF-8");
        assertThatThrownBy(() -> SeedSources.codes(missing)).isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining(missing.toString());
    }
}
