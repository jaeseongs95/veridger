// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.secret;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.FailureException;
import org.veridger.servertool.ServerErrorCode;

@VeridgerKind("UNIT")
class SecretNameTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6394")
    @ParameterizedTest(name = "[{index}] refused")
    @DisplayName("SEC-005 names that are not ^[a-z][a-z0-9._-]{0,63}$ are refused")
    @ValueSource(strings = {"../x", "a/b", "a\\b", "", "Upper", "A", ".hidden", "-lead", "9lead", "a b", "a\n", "nameé"})
    @NullSource
    void sec005_refusesInvalidNames(@Nullable String name) {
        assertThatThrownBy(() -> new SecretName(name))
                .isInstanceOfSatisfying(FailureException.class, e -> assertThat(e.code()).isEqualTo(ServerErrorCode.INVALID_SECRET_NAME));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6395")
    @Test
    @DisplayName("SEC-005 a 200 character name is refused and the error carries no echo of it")
    void sec005_refusesLongName() {
        String name = "a".repeat(200);
        assertThatThrownBy(() -> new SecretName(name))
                .isInstanceOfSatisfying(FailureException.class, e -> {
                    assertThat(e.code()).isEqualTo(ServerErrorCode.INVALID_SECRET_NAME);
                    assertThat(e.arguments()).isEmpty();
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6396")
    @ParameterizedTest(name = "[{index}] accepted")
    @DisplayName("SEC-005 accepted names include cloudflare-api-token")
    @ValueSource(strings = {"cloudflare-api-token", "a", "ledger.mcp.bearer-token", "db_password", "x9.-_"})
    void sec005_acceptsValidNames(String name) {
        assertThatCode(() -> new SecretName(name)).doesNotThrowAnyException();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6397")
    @Test
    @DisplayName("SEC-005 the length limit is 64 characters")
    void sec005_lengthBoundary() {
        assertThatCode(() -> new SecretName("a".repeat(64))).doesNotThrowAnyException();
        assertThatThrownBy(() -> new SecretName("a".repeat(65)))
                .isInstanceOfSatisfying(FailureException.class, e -> assertThat(e.code()).isEqualTo(ServerErrorCode.INVALID_SECRET_NAME));
    }
}
