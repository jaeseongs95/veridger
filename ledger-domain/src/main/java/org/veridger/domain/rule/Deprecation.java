// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.attestation.ProductVersion;
import org.veridger.domain.value.VisibleText;

/**
 * A part of the public contract that is to go (docs/compatibility.md, deprecation): it was marked deprecated in the minor
 * release {@code since}, keeps working for the rest of that major version, and is removed in the next major version
 * ({@link #removedIn}); {@code replacement} says what to use instead. One entry of {@link Deprecations}, the one list that
 * every place that shows a deprecation reads: the tool and argument descriptions of the MCP server, the warning of
 * {@code ledger-cli}, the log of the services and the {@code Deprecated} section of the release note of {@code since}.
 *
 * @param kind        what kind of contract it is
 * @param name        its name as the user writes it: the tool ({@code ledger_x}), the tool and the top-level argument
 *                    ({@code ledger_x.argument}), the command ({@code command}), the command and the option
 *                    ({@code command --option}) or the setting key ({@code ledger.x.y})
 * @param since       the release that marked it, {@code MAJOR.MINOR.PATCH}
 * @param replacement what replaces it, as the user writes it
 */
public record Deprecation(Kind kind, String name, String since, String replacement) {

    /** The kinds of contract that can be deprecated, each with the form of its name. */
    public enum Kind {
        TOOL("[a-z][a-z0-9_]{0,63}"),
        PARAMETER("[a-z][a-z0-9_]{0,63}\\.[A-Za-z][A-Za-z0-9_]{0,63}"),
        CLI_COMMAND("[a-z][a-z0-9-]{0,63}"),
        /** A command that leaves {@code ledger-cli} and stays in the program that the replacement names, under the same name. */
        MOVED_CLI_COMMAND("[a-z][a-z0-9-]{0,63}"),
        CLI_OPTION("[a-z][a-z0-9-]{0,63} --[a-z][a-z0-9-]{0,63}"),
        SETTING("[a-z][a-z0-9-]*(\\.[a-z][a-z0-9-]*)+");

        private final Pattern name;

        Kind(String name) {
            this.name = Pattern.compile(name);
        }

        boolean names(String text) {
            return name.matcher(text).matches();
        }
    }

    public Deprecation(Kind kind, @Nullable String name, @Nullable String since, @Nullable String replacement) {
        if (name == null || !kind.names(name)) {
            throw new IllegalArgumentException("not the name of a " + kind + ": " + name);
        }
        if (since == null || !ProductVersion.isVersion(since)) {
            throw new IllegalArgumentException("since must be a release MAJOR.MINOR.PATCH: " + since);
        }
        if (!VisibleText.hasVisibleGlyph(replacement)) {
            throw new IllegalArgumentException("a deprecation names its replacement");
        }
        this.kind = kind;
        this.name = name;
        this.since = since;
        this.replacement = replacement;
    }

    /** The major version that removes it: the one after the major version of {@link #since}. */
    public int removedIn() {
        return ProductVersion.parse(since).orElseThrow().major() + 1;
    }
}
