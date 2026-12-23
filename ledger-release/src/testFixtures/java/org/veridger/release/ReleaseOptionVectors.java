// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.release;

import java.util.List;

/**
 * The values of the options that name a release, for the tests of every entry point that takes them: the Java commands, the
 * settings of the admin console and the scripts in {@code deploy/}. All of them must agree on every value.
 */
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
    public static final List<String> VALID_TAGS = List.of("v0.0.1", "v18.0.0", "v10.20.30");

    /** Release tags that every entry point refuses. */
    public static final List<String> INVALID_TAGS = List.of("v1..2.3", "v1.2", "v1.2.3.4", "v.1.2.3", "v1.2.3.", "v1.2.3-rc1",
            "v01.2.3", "v1.02.3", "v1.2.03", "V1.2.3", "v1.2.99999999999", "v1.2.٣",
            " v1.2.3", "v1.2.3 ", "v+1.2.3");

    /** Whole numbers of seconds for a health wait that every entry point refuses. */
    public static final List<String> INVALID_HEALTH_CEILINGS = List.of("0", "-1", "9999999999999", "99999999999999999999", "2147483648",
            "1.5", "abc", "+60", "060", " 60", "60 ");

    /** Ports that every entry point refuses, whatever range it allows. */
    public static final List<String> INVALID_PORTS = List.of("0", "-1", "+8765", "08765", " 8765", "8765 ", "87 65", "8765.0", "0x223D",
            "٨٧٦٥", "65536", "99999999999");

    /** Paths that every entry point refuses on every system. */
    public static final List<String> INVALID_PATHS = List.of("C:rel", "NUL", "//server/share/jars", "\\\\server\\share");

    private ReleaseOptionVectors() {
    }
}
