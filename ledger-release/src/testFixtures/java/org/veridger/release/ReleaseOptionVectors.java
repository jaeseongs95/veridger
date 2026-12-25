// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.release;

import java.util.List;
import java.util.Locale;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The values of the options that name a release, and the lines of its {@code SHA256SUMS}, for the tests of every entry point
 * that takes them: the Java commands, the settings of the admin console and the scripts in {@code deploy/}. All of them must
 * agree on every value.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ReleaseOptionVectors {

    /** Repositories that every entry point accepts. */
    public static final List<String> VALID_REPOSITORIES = List.of("owner/repo", "Owner-1/repo_2.x", "a/b", "o/.github",
            "o".repeat(100) + "/" + "r".repeat(100));

    /** Repositories that every entry point refuses. */
    public static final List<String> INVALID_REPOSITORIES = List.of("owner", "owner/", "/repo", "a/b/c", "owner/repo name",
            "owner/..", "../repo", "../..", "./.", "owner/.", "./repo", "owner/re..po", "https://github.com/a/b", "owner\\repo",
            "owner/repo?x=1", "owner/%2e%2e", "o".repeat(101) + "/repo",
            "owner/" + "r".repeat(101), " owner/repo", "owner/repo ");

    /** Release tags that every entry point accepts. */
    public static final List<String> VALID_TAGS = List.of("v0.0.1", "v18.0.0", "v10.20.30", "v1.2.999999999");

    /** Release tags that every entry point refuses; the last three have an empty number and no more than two dots. */
    public static final List<String> INVALID_TAGS = List.of("v1..2.3", "v1.2", "v1.2.3.4", "v.1.2.3", "v1.2.3.", "v1.2.3-rc1",
            "v01.2.3", "v1.02.3", "v1.2.03", "V1.2.3", "v1.2.1000000000", "v1.2.2147483647", "v1.2.99999999999", "v1.2.٣",
            " v1.2.3", "v1.2.3 ", "v+1.2.3", "v.2.3", "v1.2.", "v1..3");

    /** Whole numbers of seconds for a health wait that every entry point refuses. */
    public static final List<String> INVALID_HEALTH_CEILINGS = List.of("0", "-1", "9999999999999", "99999999999999999999", "2147483648",
            "1.5", "abc", "+60", "060", " 60", "60 ");

    /** Ports that every entry point refuses, whatever range it allows. */
    public static final List<String> INVALID_PORTS = List.of("0", "-1", "+8765", "08765", " 8765", "8765 ", "87 65", "8765.0", "0x223D",
            "٨٧٦٥", "65536", "99999999999");

    /** Paths that every entry point refuses on every system. */
    public static final List<String> INVALID_PATHS = List.of("C:rel", "NUL", "//server/share/jars", "\\\\server\\share",
            "\\/server/share", "/\\server/share", "\\\\?\\C:\\x", "\\\\.\\C:\\x");

    private static final String DIGEST = "0a".repeat(32);

    /** Lines that every reader of {@code SHA256SUMS} accepts together, after an entry for {@code ledger-cli.jar}. */
    public static final List<String> VALID_SUMS_LINES = List.of("", "  ", "\t", "#", "# one # two", " \t# \"a\" & b | c > d % e ! é",
            DIGEST + "  other.jar", DIGEST.toUpperCase(Locale.ROOT) + " *starred.jar", " " + DIGEST + "\ttabs.jar\t",
            DIGEST + "  .con", DIGEST + "  a..b", DIGEST + "  console.jar", DIGEST + "  com10.jar");

    /** Lines of which every reader of {@code SHA256SUMS} refuses each one, after an entry for {@code ledger-cli.jar}. */
    public static final List<String> INVALID_SUMS_LINES = List.of("; comment", "GARBAGE LINE", DIGEST, DIGEST + "  *",
            DIGEST + "  a b", DIGEST + "  * a", DIGEST + "  **a", DIGEST + "  a*b", DIGEST + "*a", DIGEST + "0  a",
            DIGEST.substring(1) + "  a", DIGEST.substring(1) + "g  a", DIGEST + "  ../evil", DIGEST + "  a/b", DIGEST + "  a\\b",
            DIGEST + "  C:a", DIGEST + "  .", DIGEST + "  ..", DIGEST + "  name.", DIGEST + "  CON", DIGEST + "  nul.tar.gz",
            DIGEST + "  Com1.jar", DIGEST + "  *lpt0", DIGEST + "  é.jar", DIGEST + "  a&b", DIGEST + "  %PATH%",
            DIGEST + "  \"a\"", DIGEST + "\u000Ba", DIGEST + "  a\r" + DIGEST + "  b", DIGEST + "  ledger-cli.jar",
            DIGEST + "  LEDGER-CLI.JAR", DIGEST + "  a\n" + DIGEST + "  a", DIGEST + "  a\n" + DIGEST + "  *A");
}
