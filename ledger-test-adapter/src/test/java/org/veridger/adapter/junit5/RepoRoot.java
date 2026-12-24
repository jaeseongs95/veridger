// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.nio.file.Path;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** The root of the repository (system property {@code veridger.repo.root} of the test task). */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class RepoRoot {

    /** The sources of this module's tests, relative to the repository root. */
    static final String TEST_SOURCES = "ledger-test-adapter/src/test/java";

    static Path path() {
        String root = System.getProperty("veridger.repo.root");
        if (root == null || root.isBlank()) {
            throw new IllegalStateException("the test task sets veridger.repo.root");
        }
        return Path.of(root).toAbsolutePath().normalize();
    }
}
