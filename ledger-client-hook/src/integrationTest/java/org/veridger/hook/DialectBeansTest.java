// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * HK-054: the three host dialects are adapter beans behind {@link HostDialect}, chosen by the client of the command line
 * through {@link HostDialects}; the common code branches on no host name (principle 3.2, checklist 30).
 */
@VeridgerKind("INT")
class DialectBeansTest {

    private static final JsonCodec CODEC = HookContext.bean(JsonCodec.class);
    private static final Map<Client, Class<? extends HostDialect>> DIALECT_OF = Map.of(
            Client.CLAUDE, ClaudeDialect.class, Client.CODEX, CodexDialect.class, Client.ANTIGRAVITY, AntigravityDialect.class);

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9346")
    @ParameterizedTest
    @EnumSource(Client.class)
    @DisplayName("HK-054 the dialect of a client is the one class of its host: claude, codex, antigravity")
    void theDialectOfAClientIsItsOwn(Client client) {
        assertThat(HookContext.bean(HostDialects.class).of(client)).isExactlyInstanceOf(DIALECT_OF.get(client));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9347")
    @Test
    @DisplayName("HK-054 a client without a dialect bean, or with two, stops the application (a start error, never a silent choice)")
    void everyClientHasExactlyOneDialect() {
        ClaudeDialect claude = new ClaudeDialect(CODEC);
        CodexDialect codex = new CodexDialect(CODEC);
        AntigravityDialect antigravity = new AntigravityDialect(CODEC);
        assertThatThrownBy(() -> new HostDialects(List.of(claude, codex))).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ANTIGRAVITY");
        assertThatThrownBy(() -> new HostDialects(List.of(claude, new ClaudeDialect(CODEC), codex, antigravity)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("CLAUDE");
    }
}
