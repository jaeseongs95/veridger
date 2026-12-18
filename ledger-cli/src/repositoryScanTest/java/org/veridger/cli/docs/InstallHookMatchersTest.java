// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The hook installers write the same tool matchers as the hook files of the clients: a tool that the hook files name and
 * the installers leave out would be called without the hook, so its call carries no attestation.
 */
class InstallHookMatchersTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Every {@code matcher} value of a hook file of a client. */
    private static List<String> clientMatchers(String file) {
        List<String> found = new ArrayList<>();
        collect(JSON.readTree(Repository.read(file)), found);
        return found;
    }

    private static void collect(JsonNode node, List<String> found) {
        if (node.isObject()) {
            JsonNode matcher = node.get("matcher");
            if (matcher != null && matcher.isString()) {
                found.add(matcher.asString());
            }
        }
        for (JsonNode child : node) {
            collect(child, found);
        }
    }

    /** The one literal assigned to {@code name} in an installer, between the quotes it uses. */
    private static String assigned(String script, String name, char quote) {
        Matcher assignment = Pattern.compile("(?m)^\\s*" + Pattern.quote(name) + "\\s*=\\s*" + quote + "([^" + quote + "]*)"
                + quote).matcher(Repository.read(script));
        assertThat(assignment.find()).as("%s assigns %s", script, name).isTrue();
        String value = assignment.group(1);
        assertThat(assignment.find()).as("%s assigns %s once", script, name).isFalse();
        return value;
    }

    @Test
    @DisplayName("ADR-47 the POSIX hook installer writes for Claude and Codex exactly the matcher of their hook files, and for "
            + "Antigravity exactly the matcher of its hook file")
    void theShellInstallerWritesTheMatchersOfTheHookFiles() {
        String flat = assigned("deploy/install-hook.sh", "flat_matcher", '"');
        assertThat(clientMatchers("clients/claude/hooks/hooks.json")).containsOnly(flat);
        assertThat(clientMatchers("clients/codex/hooks/hooks.json")).containsOnly(flat);
        assertThat(clientMatchers("clients/antigravity/hooks.json"))
                .containsOnly(assigned("deploy/install-hook.sh", "agy_matcher", '"'));
    }

    @Test
    @DisplayName("ADR-48 the Windows hook installer writes for Claude and Codex exactly the matcher of their hook files, and "
            + "for Antigravity exactly the matcher of its hook file")
    void theWindowsInstallerWritesTheMatchersOfTheHookFiles() {
        String flat = assigned("deploy/install-hook.cmd", "$flatMatcher", '\'');
        assertThat(clientMatchers("clients/claude/hooks/hooks.json")).containsOnly(flat);
        assertThat(clientMatchers("clients/codex/hooks/hooks.json")).containsOnly(flat);
        assertThat(clientMatchers("clients/antigravity/hooks.json"))
                .containsOnly(assigned("deploy/install-hook.cmd", "$agyMatcher", '\''));
    }

    @Test
    @DisplayName("All seven hook matchers select every attested write, read, and attachment tool from write-tool-vectors.json including ledger_test_case_save")
    void allSevenMatchersCoverEveryContractTool() {
        JsonNode vectors = JSON.readTree(Repository.read("ledger-attestation/src/testFixtures/resources/contract/write-tool-vectors.json"));
        List<String> expectedTools = new ArrayList<>();
        for (String group : List.of("write", "read", "attachment")) {
            JsonNode arr = vectors.path(group);
            assertThat(arr.isArray()).as("%s in write-tool-vectors.json", group).isTrue();
            for (JsonNode item : arr) {
                expectedTools.add(item.asString());
            }
        }
        assertThat(expectedTools).contains("ledger_test_case_save", "ledger_test_sync", "ledger_test_results", "ledger_tests");

        List<Pattern> flatMatchers = List.of(
                Pattern.compile(clientMatchers("clients/claude/hooks/hooks.json").getFirst()),
                Pattern.compile(clientMatchers("clients/codex/hooks/hooks.json").getFirst()),
                Pattern.compile(assigned("deploy/install-hook.sh", "flat_matcher", '"')),
                Pattern.compile(assigned("deploy/install-hook.cmd", "$flatMatcher", '\'')));
        List<Pattern> agyMatchers = List.of(
                Pattern.compile(clientMatchers("clients/antigravity/hooks.json").getFirst()),
                Pattern.compile(assigned("deploy/install-hook.sh", "agy_matcher", '"')),
                Pattern.compile(assigned("deploy/install-hook.cmd", "$agyMatcher", '\'')));

        for (String tool : expectedTools) {
            String flatName = "mcp__veridger__" + tool;
            for (Pattern p : flatMatchers) {
                assertThat(p.matcher(flatName).find()).as("flat matcher selects %s", flatName).isTrue();
            }
            String agyName = "mcp:veridger:" + tool;
            for (Pattern p : agyMatchers) {
                assertThat(p.matcher(agyName).find()).as("antigravity matcher selects %s", agyName).isTrue();
            }
        }
    }
}
