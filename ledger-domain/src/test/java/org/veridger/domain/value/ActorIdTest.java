// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.testing.Refusals.refusal;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ValidationReason;

/** DOM-003: a stored actor is an author or an imported name, and its session key keeps the client. */
@VeridgerKind("UNIT")
class ActorIdTest {

    @DisplayName("DOM-003: session key keeps the client")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2182")
    void dom003_sessionKeyKeepsTheClient() {
        assertThat(AuthorId.of("claude:1").sessionKey()).isEqualTo(new SessionKey("claude:1"));
        assertThat(new SessionKey("claude:1")).isNotEqualTo(new SessionKey("codex:1"));
        assertThat(ActorId.ofStored("someone")).isInstanceOf(ImportedActorId.class);
        assertThat(ActorId.ofStored("someone").sessionKey()).isNotEqualTo(AuthorId.of("claude:1").sessionKey());
        assertThat(ActorId.ofStored("claude:1")).isInstanceOf(AuthorId.class);
        assertThat(ActorId.ofStored("claude:1").sessionKey()).isEqualTo(AuthorId.of("claude:1").sessionKey());
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2139")
    @DisplayName("DOM-037 session key extracts vendor cleanly")
    void sessionKeyClient() {
        assertThat(new SessionKey("claude:1").vendor()).hasValue("claude");
        assertThat(new SessionKey("codex:7").vendor()).hasValue("codex");
        assertThat(ActorId.ofStored("claude:1").sessionKey().vendor()).hasValue("claude");
        assertThat(new ImportedActorId("someone").sessionKey().vendor()).isEmpty();
        assertThat(new ImportedActorId(":x").sessionKey().vendor()).isEmpty();
        assertThat(new ImportedActorId("has space:x").sessionKey().vendor()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7785")
    @Test
    @DisplayName("an imported actor id needs a visible character; its other characters stay as they were stored")
    void anImportedActorIsVisible() {
        for (String blank : List.of("", "  ", "\u00A0", Character.toString(0x3164), Character.toString(0x2800), "\u0301")) {
            assertThatThrownBy(() -> new ImportedActorId(blank))
                    .satisfies(refusal("actor_id", ValidationReason.IMPORTED_ACTOR_ID_LENGTH, "1", "200"));
        }
        assertThatThrownBy(() -> new ImportedActorId(null))
                .satisfies(refusal("actor_id", ValidationReason.IMPORTED_ACTOR_ID_LENGTH, "1", "200"));
        assertThat(new ImportedActorId("old\tname").value()).isEqualTo("old\tname");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7786")
    @Test
    @DisplayName("the length of an imported actor id counts characters: 200 outside the basic plane pass, 201 do not")
    void anImportedActorCountsCharacters() {
        String astral = "\uD83D\uDE00";
        assertThat(new ImportedActorId(astral.repeat(200)).value()).isEqualTo(astral.repeat(200));
        assertThatThrownBy(() -> new ImportedActorId(astral.repeat(201)))
                .satisfies(refusal("actor_id", ValidationReason.IMPORTED_ACTOR_ID_LENGTH, "1", "200"));
    }
}
