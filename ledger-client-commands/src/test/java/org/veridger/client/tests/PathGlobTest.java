// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.PatternSyntaxException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The globs that a person gives a command. */
@VeridgerKind("UNIT")
class PathGlobTest {

    private static final List<Path> PATHS = List.of(Path.of("a.xml"), Path.of("A.XML"), Path.of("b1.xml"), Path.of("b-.xml"),
            Path.of("^1.xml"), Path.of("build", "a.xml"), Path.of("build", "deep", "b1.xml"), Path.of("build", "a.txt"),
            Path.of("a,b}.xml"), Path.of("\uD83D\uDE00.xml"));

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7675")
    @ParameterizedTest
    @ValueSource(strings = {"*.xml", "**.xml", "**/*.xml", "**", "*", "?.xml", "a?xml", "[ab].xml", "[a-b]1.xml", "[!a-b]?.xml",
            "[^1]1.xml", "[b][-1].xml", "[b][1-].xml", "{a,b1}.xml", "build/{a.*,deep/**}", "{,build/}a.xml", "build/*",
            "build/**/b?.xml", "***.xml", "a,b}.xml", "a.xml", "build", "B1.XML", "[A-B]1.xml"})
    @DisplayName("a glob matches the paths that the matcher of the host matches")
    void matchesAsTheHostDoes(String glob) {
        var host = FileSystems.getDefault().getPathMatcher("glob:" + glob);
        PathGlob own = new PathGlob(glob);

        assertThat(PATHS).allSatisfy(path -> assertThat(own.matches(path)).as("%s on %s", glob, path).isEqualTo(host.matches(path)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7676")
    @ParameterizedTest
    @ValueSource(strings = {"[unclosed", "[", "[]", "[b-a]", "[a/b]", "{a,b", "{a,{b,c}}", "[a-b-c]", "[a-b-]", "[--a]", "[!--]"})
    @DisplayName("a set or a group that is not whole is refused")
    void refusesABrokenGlob(String glob) {
        assertThatThrownBy(() -> new PathGlob(glob)).isInstanceOfSatisfying(PatternSyntaxException.class,
                refused -> assertThat(refused.getPattern()).isEqualTo(glob));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7677")
    @ParameterizedTest
    @CsvSource({"**/, 40", "*a, 40", "'{a,aa}', 40", "**/, 2000"})
    @DisplayName("many wildcards on a long path that does not match are answered at once")
    void staysLinear(String repeated, int times) {
        Path path = Path.of("a/".repeat(times) + "a".repeat(times) + "c");

        assertThat(new PathGlob(repeated.repeat(times) + "b").matches(path)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7678")
    @Test
    @DisplayName("a set of very many characters is answered like a short one")
    void takesALongSet() {
        PathGlob glob = new PathGlob("[" + "b".repeat(100_000) + "c-d].xml");

        assertThat(glob.matches(Path.of("d.xml"))).isTrue();
        assertThat(glob.matches(Path.of("a.xml"))).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7679")
    @Test
    @DisplayName("a wildcard inside a name never crosses a folder, and two of them do")
    void crossesFoldersOnlyWithTwo() {
        Path deep = Path.of("build", "deep", "b1.xml");

        assertThat(new PathGlob("build/*.xml").matches(deep)).isFalse();
        assertThat(new PathGlob("build/**.xml").matches(deep)).isTrue();
    }
}
