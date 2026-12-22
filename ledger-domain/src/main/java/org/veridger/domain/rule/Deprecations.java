// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.veridger.domain.rule.Deprecation.Kind;

/**
 * The one list of the deprecated parts of the contract (docs/compatibility.md): a part is deprecated by adding it here in a
 * minor release, together with its replacement, and removed, with its entry, in the next major version. Everything that tells
 * a user about a deprecation reads this list, so a deprecation is shown everywhere or nowhere: the MCP server puts a notice in
 * front of the description of a deprecated tool or argument, {@code ledger-cli} warns when a deprecated command or option is
 * used, the services log a deprecated setting that is set, and the release note of the release that deprecated it names it in
 * its {@code Deprecated} section (a documentation test checks that).
 */
public final class Deprecations {

    /** The deprecations of this release. {@code tests-migrate} only brings the sources of 17.x over, so it goes with 18.x. */
    public static final Deprecations PRODUCT = new Deprecations(List.of(new Deprecation(Kind.CLI_COMMAND, "tests-migrate",
            "18.0.0", "the numbers and kinds that the sources state themselves (docs/test-adapters.md)")));

    private final List<Deprecation> entries;

    /**
     * @throws IllegalArgumentException when one kind of contract names the same part twice
     */
    public Deprecations(List<Deprecation> entries) {
        Set<String> seen = new HashSet<>();
        for (Deprecation entry : entries) {
            if (!seen.add(entry.kind() + " " + entry.name())) {
                throw new IllegalArgumentException("deprecated twice: " + entry.kind() + " " + entry.name());
            }
        }
        this.entries = List.copyOf(entries);
    }

    /** Every entry, in the order of the list. */
    public List<Deprecation> all() {
        return entries;
    }

    /** The deprecation of the tool. */
    public Optional<Deprecation> tool(String tool) {
        return find(Kind.TOOL, tool);
    }

    /** The deprecation of a top-level argument of the tool. */
    public Optional<Deprecation> parameter(String tool, String argument) {
        return find(Kind.PARAMETER, tool + "." + argument);
    }

    /** The deprecation of the command of {@code ledger-cli}. */
    public Optional<Deprecation> cliCommand(String command) {
        return find(Kind.CLI_COMMAND, command);
    }

    /** The deprecation of the option ({@code --option}, given without its dashes) of the command. */
    public Optional<Deprecation> cliOption(String command, String option) {
        return find(Kind.CLI_OPTION, command + " --" + option);
    }

    /** The deprecations of one kind, in the order of the list. */
    public List<Deprecation> of(Kind kind) {
        return entries.stream().filter(entry -> entry.kind() == kind).toList();
    }

    private Optional<Deprecation> find(Kind kind, String name) {
        return entries.stream().filter(entry -> entry.kind() == kind && Objects.equals(entry.name(), name)).findFirst();
    }
}
