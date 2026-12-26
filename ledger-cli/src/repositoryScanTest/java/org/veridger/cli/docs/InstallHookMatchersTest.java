// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The hook installers write the same tool matchers as the hook files of the clients: a tool that the hook files name and
 * the installers leave out would be called without the hook, so its call carries no attestation.
 */
@VeridgerKind("UNIT")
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

    /** Extracts a concatenated Java string constant from {@code HookConfigMerger.java}. */
    private static String javaConstant(String name) {
        String source = Repository.read(
                "ledger-client-resident/src/main/java/org/veridger/hook/install/HookConfigMerger.java");
        Matcher decl = Pattern.compile(
                "(?s)public static final String " + Pattern.quote(name) + "\\s*=\\s*(.*?);")
                .matcher(source);
        assertThat(decl.find()).as("HookConfigMerger defines %s", name).isTrue();
        String expr = decl.group(1);
        Matcher literal = Pattern.compile("\"((?:\\\\.|[^\"\\\\])*)\"").matcher(expr);
        StringBuilder value = new StringBuilder();
        while (literal.find()) {
            value.append(literal.group(1).replace("\\\\", "\\").replace("\\\"", "\""));
        }
        assertThat(value.toString()).as("non-empty %s constant", name).isNotEmpty();
        return value.toString();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7157")
    @Test
    @DisplayName("HookConfigMerger writes for Claude and Codex the exact matcher of their hook files, and for Antigravity the exact matcher of its hook file")
    void theHookConfigMergerWritesTheMatchersOfTheHookFiles() {
        String flat = javaConstant("FLAT_MATCHER");
        assertThat(clientMatchers("clients/claude/hooks/hooks.json")).containsOnly(flat);
        assertThat(clientMatchers("clients/codex/hooks/hooks.json")).containsOnly(flat);
        assertThat(clientMatchers("clients/antigravity/hooks.json"))
                .containsOnly(javaConstant("ANTIGRAVITY_MATCHER"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7158")
    @Test
    @DisplayName("All five hook matchers select every attested write, read, attachment, and client tool from write-tool-vectors.json including ledger_test_case_save")
    void allFiveMatchersCoverEveryContractTool() {
        JsonNode vectors = JSON.readTree(Repository.read("ledger-attestation/src/testFixtures/resources/contract/write-tool-vectors.json"));
        List<String> expectedTools = new ArrayList<>();
        for (String group : List.of("write", "read", "attachment", "client")) {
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
                Pattern.compile(javaConstant("FLAT_MATCHER")));
        List<Pattern> agyMatchers = List.of(
                Pattern.compile(clientMatchers("clients/antigravity/hooks.json").getFirst()),
                Pattern.compile(javaConstant("ANTIGRAVITY_MATCHER")));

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
