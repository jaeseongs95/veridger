// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.release;

import java.util.List;

/**
 * The values of the options that name a release, for the tests of every entry point that takes them: the Java commands, the
 * settings of the admin console and the scripts in {@code deploy/}. All of them must agree on every value.
 */
public final class ReleaseOptionVectors {

    /** Repositories that every entry point accepts. */
    public static final List<String> VALID_REPOSITORIES = List.of("owner/repo", "Owner-1/repo_2.x", "a/b", "o/.github");

    /** Repositories that every entry point refuses. */
    public static final List<String> INVALID_REPOSITORIES = List.of("owner", "owner/", "/repo", "a/b/c", "owner/repo name",
            "owner/..", "../repo", "../..", "./.", "owner/.", "./repo", "owner/re..po", "https://github.com/a/b", "owner\\repo",
            "owner/repo?x=1", "owner/%2e%2e");

    /** Release tags that every entry point accepts. */
    public static final List<String> VALID_TAGS = List.of("v0.0.1", "v18.0.0", "v10.20.30");

    /** Release tags that every entry point refuses. */
    public static final List<String> INVALID_TAGS = List.of("v1..2.3", "v1.2", "v1.2.3.4", "v.1.2.3", "v1.2.3.", "v1.2.3-rc1",
            "v01.2.3", "v1.02.3", "v1.2.03", "V1.2.3", "v1.2.99999999999", "v1.2.٣");

    /** Whole numbers of seconds for a health wait that every entry point refuses. */
    public static final List<String> INVALID_HEALTH_CEILINGS = List.of("0", "-1", "9999999999999", "99999999999999999999", "2147483648",
            "1.5", "abc");

    private ReleaseOptionVectors() {
    }
}
