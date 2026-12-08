// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.seed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Boundary, blank-line, length-limit, control-character, and encoding tests for {@link SeedSources}. */
class SeedSourcesBoundaryTest {

    private static final String HEADER = "code\tname_ko\tname_en\tdescription_ko\tdescription_en";

    @TempDir
    Path directory;

    @Test
    @DisplayName("Category parser skips blank lines and accepts exact maximum lengths for code, names, and descriptions")
    void codesSkipBlankLinesAndAcceptExactMaxLengths() throws IOException {
        String maxCode = "A" + "B".repeat(31);
        String maxNameKo = "가".repeat(200);
        String maxNameEn = "n".repeat(200);
        String maxDescKo = "설".repeat(500);
        String maxDescEn = "d".repeat(500);

        Path file = directory.resolve(SeedSources.CATEGORIES);
        Files.writeString(file, HEADER + "\n"
                + "\n"
                + "   \n"
                + maxCode + "\t" + maxNameKo + "\t" + maxNameEn + "\t" + maxDescKo + "\t" + maxDescEn + "\n"
                + "\t\n"
                + "SECOND_1\t둘째\tSecond\t설명\tDescription\n"
                + "   \n", StandardCharsets.UTF_8);

        List<SeedCode> parsed = SeedSources.codes(file);

        assertThat(parsed).containsExactly(
                new SeedCode(SeedSchema.CATEGORY_GROUP, maxCode, maxNameKo, maxNameEn, maxDescKo, maxDescEn, 10, SeedSchema.ACTIVE),
                new SeedCode(SeedSchema.CATEGORY_GROUP, "SECOND_1", "둘째", "Second", "설명", "Description", 20, SeedSchema.ACTIVE));
    }

    static Stream<Arguments> invalidCategoryFiles() {
        String maxName = "n".repeat(200);
        String overName = "n".repeat(201);
        String maxDesc = "d".repeat(500);
        String overDesc = "d".repeat(501);
        return Stream.of(
                Arguments.of("", "issue-categories.tsv:1", "header"),
                Arguments.of(HEADER + "\n\n   \n", "issue-categories.tsv:1", "no code"),
                Arguments.of(HEADER + "\nAAA\t첫째\tFirst\t설명\tDesc\textra\n", "issue-categories.tsv:2", "found 6"),
                Arguments.of(HEADER + "\nAAA\t 첫째\tFirst\t설명\tDesc\n", "issue-categories.tsv:2", "white space"),
                Arguments.of(HEADER + "\nAAA\t첫째 \tFirst\t설명\tDesc\n", "issue-categories.tsv:2", "white space"),
                Arguments.of(HEADER + "\n" + "A".repeat(33) + "\t첫째\tFirst\t설명\tDesc\n", "issue-categories.tsv:2", "code must be"),
                Arguments.of(HEADER + "\nAAA\t" + overName + "\tFirst\t설명\tDesc\n", "issue-categories.tsv:2", "longer than 200"),
                Arguments.of(HEADER + "\nAAA\t" + maxName + "\t" + overName + "\t설명\tDesc\n", "issue-categories.tsv:2", "longer than 200"),
                Arguments.of(HEADER + "\nAAA\t" + maxName + "\t" + maxName + "\t" + overDesc + "\tDesc\n", "issue-categories.tsv:2", "longer than 500"),
                Arguments.of(HEADER + "\nAAA\t" + maxName + "\t" + maxName + "\t" + maxDesc + "\t" + overDesc + "\n", "issue-categories.tsv:2", "longer than 500"),
                Arguments.of(HEADER + "\nAAA\tX\u001fY\tZ\t설명\tDesc\n", "issue-categories.tsv:2", "control character"),
                Arguments.of(HEADER + "\nAAA\tX\tY\u001fZ\t설명\tDesc\n", "issue-categories.tsv:2", "control character"),
                Arguments.of(HEADER + "\nAAA\t첫째\tFirst\t설\u001f명\tDesc\n", "issue-categories.tsv:2", "control character"),
                Arguments.of(HEADER + "\nAAA\t첫째\tFirst\t설명\tDe\u001fsc\n", "issue-categories.tsv:2", "control character"),
                Arguments.of(HEADER + "\nAAA\t첫\u0007째\tFirst\t설명\tDesc\n", "issue-categories.tsv:2", "control character"),
                Arguments.of(HEADER + "\nAAA\t첫\u007f째\tFirst\t설명\tDesc\n", "issue-categories.tsv:2", "control character"));
    }

    @ParameterizedTest
    @MethodSource("invalidCategoryFiles")
    @DisplayName("Category parser rejects empty files, padded cells, wrong column counts, and over-length fields with file and line")
    void codesRejectInvalidBoundaryInputs(String content, String location, String reason) throws IOException {
        Path file = directory.resolve(SeedSources.CATEGORIES);
        Files.writeString(file, content, StandardCharsets.UTF_8);

        assertThatThrownBy(() -> SeedSources.codes(file))
                .isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining(location)
                .hasMessageContaining(reason);
    }

    @Test
    @DisplayName("Defaults parser skips blank lines and comments, preserves insertion order, and accepts exact maximum lengths")
    void defaultsSkipBlankLinesAndAcceptExactMaxLengths() throws IOException {
        String maxName = "a" + "b".repeat(63);
        String maxValue = "v".repeat(200);
        Path file = directory.resolve(SeedSources.DEFAULTS_FILE);
        Files.writeString(file, "\n# header comment\n   \n"
                + maxName + "=" + maxValue + "\n"
                + "\n"
                + "mcp-port=9000\n"
                + "   \n", StandardCharsets.UTF_8);

        Map<String, String> parsed = SeedSources.defaults(file);

        assertThat(parsed.keySet()).containsExactly(maxName, "mcp-port");
        assertThat(parsed.get(maxName)).isEqualTo(maxValue);
        assertThat(parsed.get("mcp-port")).isEqualTo("9000");
        assertThatThrownBy(() -> parsed.put("extra", "1"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    static Stream<Arguments> invalidDefaultsFiles() {
        return Stream.of(
                Arguments.of("", "install-defaults.properties:1", "no default"),
                Arguments.of("\n   \n# comment only\n", "install-defaults.properties:1", "no default"),
                Arguments.of("Upper-key=demo\n", "install-defaults.properties:1", "name must be"),
                Arguments.of("1port=9000\n", "install-defaults.properties:1", "name must be"),
                Arguments.of("a".repeat(65) + "=demo\n", "install-defaults.properties:1", "name must be"),
                Arguments.of("instance-name=demo \n", "install-defaults.properties:1", "white space"),
                Arguments.of("instance-name=" + "v".repeat(201) + "\n", "install-defaults.properties:1", "longer than 200"),
                Arguments.of("instance-name=de\u0007mo\n", "install-defaults.properties:1", "control character"),
                Arguments.of("instance-name=de\tmo\n", "install-defaults.properties:1", "control character"));
    }

    @ParameterizedTest
    @MethodSource("invalidDefaultsFiles")
    @DisplayName("Defaults parser rejects empty files, invalid names, trailing whitespace, over-length values, and control characters")
    void defaultsRejectInvalidBoundaryInputs(String content, String location, String reason) throws IOException {
        Path file = directory.resolve(SeedSources.DEFAULTS_FILE);
        Files.writeString(file, content, StandardCharsets.UTF_8);

        assertThatThrownBy(() -> SeedSources.defaults(file))
                .isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining(location)
                .hasMessageContaining(reason);
    }

    @Test
    @DisplayName("Seed source readers wrap malformed UTF-8 files in SeedUnavailableException naming the file")
    void malformedUtf8SourcesFailWithSeedUnavailableException() throws IOException {
        byte[] invalidUtf8 = new byte[] {(byte) 0xFF, (byte) 0xFE, (byte) 0xFD};
        Path badCategories = directory.resolve(SeedSources.CATEGORIES);
        Path badDefaults = directory.resolve(SeedSources.DEFAULTS_FILE);
        Files.write(badCategories, invalidUtf8);
        Files.write(badDefaults, invalidUtf8);

        assertThatThrownBy(() -> SeedSources.codes(badCategories))
                .isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining(SeedSources.CATEGORIES)
                .hasMessageContaining("UTF-8");
        assertThatThrownBy(() -> SeedSources.defaults(badDefaults))
                .isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining(SeedSources.DEFAULTS_FILE)
                .hasMessageContaining("UTF-8");
    }
}
