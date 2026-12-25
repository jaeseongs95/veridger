// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import java.util.Locale;
import java.util.Set;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/** A language whose sources {@code tests-scan} reads, with the names that {@code --lang} takes for it. */
@RequiredArgsConstructor
enum SourceScanLanguage {
    JAVA("java", Set.of("java")),
    JS("js", Set.of("js", "ts", "javascript", "typescript", "node")),
    PYTHON("python", Set.of("py", "python"));

    /** The name of the language in the output of the command. */
    @Getter(AccessLevel.PACKAGE)
    private final String token;
    private final Set<String> names;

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
