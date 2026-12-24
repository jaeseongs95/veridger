// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.seed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * SET-005: the two text files of the seed. A good file reads as it is written; a bad line is refused with the name of the file, the
 * number of the line and the reason, so no seed is ever taken from a half-valid source.
 */
@VeridgerKind("UNIT")
class SeedSourcesTest {

    private static final String HEADER = "code\tname_ko\tname_en\tdescription_ko\tdescription_en";
    private static final String GOOD = "AAA\t첫째\tFirst\t설명\tDescription";

    private static List<SeedCode> codes(String content) {
        return SeedSources.codes(content.getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, String> defaults(String content) {
        return SeedSources.defaults(content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2649")
    @DisplayName("SET-005 the codes are read in file order as issue categories with the sort order 10, 20, ...; blank lines are "
            + "skipped and a code of 32, a name of 200 and a description of 500 characters are accepted")
    void categoriesReadInFileOrder() {
        String code = "A" + "b".repeat(31);
        String nameKo = "가".repeat(200);
        String nameEn = "n".repeat(200);
        String descriptionKo = "설".repeat(500);
        String descriptionEn = "d".repeat(500);
        String file = String.join("\n", HEADER, "", "   ",
                String.join("\t", code, nameKo, nameEn, descriptionKo, descriptionEn), "\t", "SECOND_1\t둘째\tSecond\t설명 둘\tTwo", "");

        assertThat(codes(file)).containsExactly(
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
                Arguments.of(HEADER + "\nAAA\t\u00A0첫째\tFirst\t설명\tDescription", 2, "white space"),
                Arguments.of(HEADER + "\nAAA\t첫째\u202F\tFirst\t설명\tDescription", 2, "white space"),
                Arguments.of(HEADER + "\nAAA\t\u2007\tFirst\t설명\tDescription", 2, "white space"),
                Arguments.of(HEADER + "\nAAA\t" + Character.toString(0x3164) + "\tFirst\t설명\tDescription", 2, "white space"),
                Arguments.of(HEADER + "\nAAA\t" + Character.toString(0x2800) + "\tFirst\t설명\tDescription", 2, "white space"),
                Arguments.of(HEADER + "\nAAA\t\u0301\tFirst\t설명\tDescription", 2, "white space"),
                Arguments.of(HEADER + "\nAAA\t\u200B첫째\tFirst\t설명\tDescription", 2, "control character"),
                Arguments.of(HEADER + "\nAAA\t첫\u202E째\tFirst\t설명\tDescription", 2, "control character"),
                Arguments.of(HEADER + "\nAAA\t\uFEFF첫째\tFirst\t설명\tDescription", 2, "control character"),
                Arguments.of(HEADER + "\nAAA\t첫\u2028째\tFirst\t설명\tDescription", 2, "control character"),
                Arguments.of(HEADER + "\nAAA\t첫\u2029째\tFirst\t설명\tDescription", 2, "control character"),
                Arguments.of(HEADER + "\n" + GOOD + "\n\u3000", 3, "found 1"),
                Arguments.of(HEADER + "\n" + GOOD + "\n\u001C", 3, "found 1"),
                Arguments.of(HEADER + "\n" + GOOD + "\n\n" + GOOD, 4, "twice"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7138")
    @Test
    @DisplayName("the lengths of the seed count characters (code points): a name of 200 and a description of 500 characters "
            + "outside the basic plane are accepted, one more is refused")
    void lengthsCountCodePoints() {
        String astral = "\uD83D\uDE80";
        String good = String.join("\t", "AAA", astral.repeat(200), "First", astral.repeat(500), "Description");
        assertThat(codes(HEADER + "\n" + good)).singleElement()
                .satisfies(code -> assertThat(code.nameKo()).isEqualTo(astral.repeat(200)));
        String tooLong = String.join("\t", "AAA", astral.repeat(201), "First", "설명", "Description");
        assertThatThrownBy(() -> codes(HEADER + "\n" + tooLong)).isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining("longer than 200");
        assertThat(defaults("instance-name=" + astral.repeat(200))).containsEntry("instance-name", astral.repeat(200));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7139")
    @Test
    @DisplayName("the texts of the seed are read in Unicode NFC, as the ledger stores its texts, and their lengths are counted after it")
    void textsAreReadInNfc() {
        String apart = Normalizer.normalize("가", Normalizer.Form.NFD);
        assertThat(apart).hasSize(2);
        assertThat(defaults("instance-name=" + apart.repeat(200))).containsEntry("instance-name", "가".repeat(200));
        String line = String.join("\t", "AAA", apart.repeat(200), "e\u0301", apart, "e\u0301".repeat(500));
        assertThat(codes(HEADER + "\n" + line)).containsExactly(new SeedCode("ISSUE_CATEGORY", "AAA", "가".repeat(200),
                "é", "가", "é".repeat(500), 10, "ACTIVE"));
        assertThatThrownBy(() -> defaults("instance-name=" + apart.repeat(201)))
                .isInstanceOf(SeedUnavailableException.class).hasMessageContaining("longer than 200");
    }

    @ParameterizedTest
    @MethodSource("badCategoryFiles")
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2650")
    @DisplayName("SET-005 a bad category file (header, no code, column count, empty or padded cell, code format, length, control "
            + "character, a code twice) is refused with the file, the line and the reason")
    void badCategoryFileIsRefused(String content, int line, String reason) {
        assertThatThrownBy(() -> codes(content)).isInstanceOf(SeedUnavailableException.class)
                .hasMessageStartingWith(SeedSources.CATEGORIES + ":" + line + ": ").hasMessageContaining(reason);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2648")
    @DisplayName("SET-005 the defaults are read in file order and cannot be changed; blank and comment lines are skipped and a name of "
            + "64 and a value of 200 characters are accepted")
    void defaultsReadInFileOrder() {
        String name = "a" + "b-9".repeat(21);
        String value = "v".repeat(200);
        Map<String, String> read = defaults(String.join("\n", "", "# the defaults", "   ", "mcp-port=9000", name + "=" + value, "",
                "admin-port=a=b"));

        assertThat(read).containsExactly(Map.entry("mcp-port", "9000"), Map.entry(name, value), Map.entry("admin-port", "a=b"));
        assertThat(read).isUnmodifiable();
    }

    static Stream<Arguments> badDefaultsFiles() {
        return Stream.of(
                Arguments.of("", 1, "no default"),
                Arguments.of("\n   \n# only a comment\n", 1, "no default"),
                Arguments.of("instance-name", 1, "name=value"),
                Arguments.of("instance-name=demo\n\u3000", 2, "name=value"),
                Arguments.of("instance-name=demo\n\u001F", 2, "name=value"),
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
                Arguments.of("instance-name=\u00A0demo", 1, "white space"),
                Arguments.of("instance-name=demo\u202F", 1, "white space"),
                Arguments.of("instance-name=" + Character.toString(0x3164), 1, "white space"),
                Arguments.of("instance-name=" + Character.toString(0x2800), 1, "white space"),
                Arguments.of("instance-name=demo" + Character.toString(0x034F), 1, "white space"),
                Arguments.of("instance-name=\u0301", 1, "white space"),
                Arguments.of("instance-name=\u200Bdemo", 1, "control character"),
                Arguments.of("instance-name=de\u202Emo", 1, "control character"),
                Arguments.of("instance-name=de\u2028mo", 1, "control character"),
                Arguments.of("# first\ninstance-name=demo\ninstance-name=other", 3, "twice"));
    }

    @ParameterizedTest
    @MethodSource("badDefaultsFiles")
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2652")
    @DisplayName("SET-005 a bad defaults file (no default, no '=', name format, empty, padded, long or controlled value, a name twice) "
            + "is refused with the file, the line and the reason")
    void badDefaultsFileIsRefused(String content, int line, String reason) {
        assertThatThrownBy(() -> defaults(content)).isInstanceOf(SeedUnavailableException.class)
                .hasMessageStartingWith(SeedSources.DEFAULTS_FILE + ":" + line + ": ").hasMessageContaining(reason);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2651")
    @DisplayName("SET-005 a source that is not UTF-8 text is refused with a message that names the file, never read with "
            + "replacement characters; line feeds, carriage returns and both end a line alike")
    void unreadableSourceIsRefused() {
        byte[] notUtf8 = {(byte) 0xFF, (byte) 0xFE, (byte) 0xFD};

        assertThatThrownBy(() -> SeedSources.codes(notUtf8)).isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining(SeedSources.CATEGORIES).hasMessageContaining("UTF-8");
        assertThatThrownBy(() -> SeedSources.defaults(notUtf8)).isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining(SeedSources.DEFAULTS_FILE).hasMessageContaining("UTF-8");
        assertThat(defaults("a=1\r\nb=2\rc=3\n")).containsExactly(Map.entry("a", "1"), Map.entry("b", "2"), Map.entry("c", "3"));
    }
}
