// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** A language whose sources {@code tests-scan} reads, with the names that {@code --lang} takes for it. */
enum SourceScanLanguage {
    JAVA("java", Set.of("java")),
    JS("js", Set.of("js", "ts", "javascript", "typescript", "node")),
    PYTHON("python", Set.of("py", "python"));

    private final String token;
    private final Set<String> names;

    SourceScanLanguage(String token, Set<String> names) {
        this.token = token;
        this.names = names;
    }

    /** The name of the language in the output of the command. */
    String token() {
        return token;
    }

    /** The language that {@code raw} names in any letter case, or null. */
    static @Nullable SourceScanLanguage parse(String raw) {
        String name = raw.strip().toLowerCase(Locale.ROOT);
        for (SourceScanLanguage language : values()) {
            if (language.names.contains(name)) {
                return language;
            }
        }
        return null;
    }
}
