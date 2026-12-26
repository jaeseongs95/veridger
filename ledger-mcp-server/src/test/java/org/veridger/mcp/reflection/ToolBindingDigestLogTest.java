// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.reflection;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.support.CapturedLog;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code ToolBinding.argumentsDigest} does not swallow the failure of the digest. Arguments that are no JSON have no
 * digest: the call goes on, and the gate refuses it for the missing digest. The reason is kept at debug level with the
 * exception as its cause, for whoever looks at why the attestation did not match.
 */
@VeridgerKind("UNIT")
@CapturedLog.Of(value = ToolBinding.class, level = Level.DEBUG)
class ToolBindingDigestLogTest {

    /** A tool that takes the attestation and one free value, as the write tools take theirs. */
    public static class Attested {

        @McpTool(name = "probe_attested", description = "Answers its arguments.")
        public List<@Nullable Object> call(@McpToolParam(required = false) @Nullable String _hostAttestation,
                @McpToolParam(required = false) @Nullable Object extra) {
            return Arrays.asList(_hostAttestation, extra);
        }
    }

    private ToolBinding binding() {
        List<ToolBinding> bindings = new ToolBindings(JsonMapper.builder().build()).bind(new Attested());
        assertThat(bindings).singleElement().extracting(ToolBinding::name).isEqualTo("probe_attested");
        return bindings.getFirst();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6901")
    @Test
    @DisplayName("arguments that are no JSON: the call goes on and exactly one debug event names the tool and carries the IllegalArgumentException as its cause")
    void aFailedDigestIsLoggedAtDebug(CapturedLog log) {
        Object answer = binding().call(Map.of("_hostAttestation", "ala3.x", "extra", Double.NaN));

        assertThat(answer).isEqualTo(List.of("ala3.x", Double.NaN));
        assertThat(log.events()).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).hasToString(Level.DEBUG.name());
            assertThat(event.getFormattedMessage()).contains("probe_attested");
            assertThat(event.getThrowableProxy().getClassName()).isEqualTo(IllegalArgumentException.class.getName());
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6902")
    @Test
    @DisplayName("arguments that are JSON, and a call without attestation: no event")
    void nothingIsLoggedWhenThereIsNothingToSay(CapturedLog log) {
        binding().call(Map.of("_hostAttestation", "ala3.x", "extra", Map.of("key", "value")));
        binding().call(Map.of("extra", Double.NaN));

        assertThat(log.events()).isEmpty();
    }
}
