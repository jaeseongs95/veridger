// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.ProductVersion;
import org.veridger.domain.rule.Deprecation.Kind;

/** The deprecations of this release. */
@VeridgerKind("UNIT")
class DeprecationsTest {

    private static final Deprecation TOOL = new Deprecation(Kind.TOOL, "ledger_old", "15.1.0", "ledger_new");

    private static final Deprecation PARAMETER = new Deprecation(Kind.PARAMETER, "ledger_issue_save.oldKey", "15.2.0",
            "newKey");

    private static final Deprecation COMMAND = new Deprecation(Kind.CLI_COMMAND, "old-command", "15.1.0", "new-command");

    private static final Deprecation OPTION = new Deprecation(Kind.CLI_OPTION, "migrate --old-flag", "15.3.1", "--new-flag");

    private static final Deprecation SETTING = new Deprecation(Kind.SETTING, "ledger.old.key", "15.1.0", "ledger.new.key");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2189")
    @Test
    @DisplayName("CMP-18 an entry names a part of its kind in the form of that kind, the release that deprecated it and a replacement; it is removed in the next major version")
    void anEntryIsChecked() {
        assertThat(List.of(TOOL, PARAMETER, COMMAND, OPTION, SETTING)).allSatisfy(entry -> assertThat(entry.removedIn())
                .isEqualTo(16));
        assertThat(new Deprecation(Kind.TOOL, "ledger_x", "9.4.2", "y").removedIn()).isEqualTo(10);
        for (@Nullable Object[] bad : new @Nullable Object[][] {{Kind.TOOL, "Ledger_X"}, {Kind.TOOL, "ledger.x"}, {Kind.TOOL, null},
                {Kind.PARAMETER, "ledger_x"}, {Kind.PARAMETER, "ledger_x.a.b"}, {Kind.CLI_COMMAND, "--migrate"}, {Kind.MOVED_CLI_COMMAND, "--migrate"},
                {Kind.CLI_OPTION, "migrate"}, {Kind.CLI_OPTION, "migrate -x"}, {Kind.SETTING, "ledger"},
                {Kind.SETTING, "Ledger.X"}}) {
            assertThatThrownBy(() -> new Deprecation(Objects.requireNonNull((Kind) bad[0]), (String) bad[1], "15.1.0", "y"))
                    .as("%s %s", bad[0], bad[1]).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageStartingWith("not the name of a ");
        }
        for (String since : new @Nullable String[] {null, "15.1", "v15.1.0", "15.1.0-rc.1"}) {
            assertThatThrownBy(() -> new Deprecation(Kind.TOOL, "ledger_x", since, "y")).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageStartingWith("since must be a release ");
        }
        for (String replacement : new @Nullable String[] {null, "", "  "}) {
            assertThatThrownBy(() -> new Deprecation(Kind.TOOL, "ledger_x", "15.1.0", replacement))
                    .isInstanceOf(IllegalArgumentException.class).hasMessage("a deprecation names its replacement");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2188")
    @Test
    @DisplayName("CMP-18 the list finds an entry by its kind and name only (one name may be a tool and a command), keeps the order, and refuses the same part twice")
    void theListFindsEntries() {
        Deprecation sameNameTool = new Deprecation(Kind.TOOL, "old", "15.1.0", "x");
        Deprecation sameNameCommand = new Deprecation(Kind.CLI_COMMAND, "old", "15.1.0", "y");
        Deprecation moved = new Deprecation(Kind.MOVED_CLI_COMMAND, "old-command", "15.1.0", "java -jar other.jar");
        Deprecations list = new Deprecations(List.of(TOOL, PARAMETER, COMMAND, OPTION, SETTING, sameNameTool, sameNameCommand, moved));
        assertThat(list.tool("old")).contains(sameNameTool);
        assertThat(list.cliCommand("old")).contains(sameNameCommand);
        assertThat(list.tool("ledger_old")).contains(TOOL);
        assertThat(list.tool("old-command")).isEmpty();
        assertThat(list.parameter("ledger_issue_save", "oldKey")).contains(PARAMETER);
        assertThat(list.parameter("ledger_spec_save", "oldKey")).isEmpty();
        assertThat(list.cliCommand("old-command")).contains(COMMAND);
        assertThat(list.movedCliCommand("old-command")).as("the command of another program is not deprecated there").contains(moved);
        assertThat(list.movedCliCommand("old")).isEmpty();
        assertThat(list.cliOption("migrate", "old-flag")).contains(OPTION);
        assertThat(list.cliOption("setup", "old-flag")).isEmpty();
        assertThat(list.of(Kind.SETTING)).containsExactly(SETTING);
        assertThat(list.all()).hasSize(8).startsWith(TOOL, PARAMETER);
        assertThatThrownBy(() -> new Deprecations(List.of(TOOL, new Deprecation(Kind.TOOL, "ledger_old", "15.2.0", "z"))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("ledger_old");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2190")
    @Test
    @DisplayName("CMP-19 every deprecation of this release names a tool of the contract, was made in this major version or before, and is gone in the major version that removes it (an entry whose removal has come fails the build)")
    void theDeprecationsOfThisReleaseKeepTheRule() {
        ProductVersion build = ProductVersion.current();
        for (Deprecation entry : Deprecations.PRODUCT.all()) {
            ProductVersion since = ProductVersion.parse(entry.since()).orElseThrow();
            assertThat(since.major()).as("%s was deprecated in this major version or the one before", entry.name())
                    .isLessThanOrEqualTo(build.major());
            assertThat(entry.removedIn()).as("%s must be removed in %s.0.0", entry.name(), entry.removedIn())
                    .isGreaterThan(build.major());
            if (entry.kind() == Kind.TOOL || entry.kind() == Kind.PARAMETER) {
                assertThat(ToolContract.all()).as(entry.name()).contains(entry.name().split("\\.", 2)[0]);
            }
        }
    }
}
