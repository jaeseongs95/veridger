// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;

/** DOM-003: a stored actor is an author or an imported name, and its session key keeps the client. */
class ActorIdTest {

    @DisplayName("DOM-003: session key keeps the client")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.IdentityTest.dom003_sessionKeyKeepsTheClient()")
    void dom003_sessionKeyKeepsTheClient() {
        assertThat(new SessionKey("claude:1")).isEqualTo(new SessionKey("claude:1"));
        assertThat(new SessionKey("claude:1")).isNotEqualTo(new SessionKey("codex:1"));
        assertThat(ActorId.ofStored("someone")).isInstanceOf(ImportedActorId.class);
        assertThat(ActorId.ofStored("someone").sessionKey()).isNotEqualTo(AuthorId.of("claude:1").sessionKey());
        assertThat(ActorId.ofStored("claude:1")).isInstanceOf(AuthorId.class);
        assertThat(ActorId.ofStored("claude:1").sessionKey()).isEqualTo(AuthorId.of("claude:1").sessionKey());
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.ValueKnowledgeTest.sessionKeyClient()")
    @DisplayName("DOM-037 session key extracts vendor cleanly")
    void sessionKeyClient() {
        assertThat(new SessionKey("claude:1").vendor()).hasValue("claude");
        assertThat(new SessionKey("codex:7").vendor()).hasValue("codex");
        assertThat(ActorId.ofStored("claude:1").sessionKey().vendor()).hasValue("claude");
        assertThat(new ImportedActorId("someone").sessionKey().vendor()).isEmpty();
        assertThat(new ImportedActorId(":x").sessionKey().vendor()).isEmpty();
        assertThat(new ImportedActorId("has space:x").sessionKey().vendor()).isEmpty();
    }
}
