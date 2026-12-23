// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.DomainFixtures;
import org.veridger.domain.value.TextRule;

/** A registered host key and its label. */
@VeridgerKind("UNIT")
class HostKeyTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5881")
    @Test
    @DisplayName("a label starts with a letter or digit, then letters, digits, dots, underscores or hyphens, up to 100 in all, and is no "
            + "fingerprint in any case")
    void theLabel() {
        String longest = "a".repeat(HostKey.LABEL_MAX);
        for (String label : new String[] {"a", "Z9", "build-01.ci_host", longest, "f".repeat(63), "g".repeat(64), "f".repeat(65)}) {
            assertThat(HostKey.isLabel(label)).as(label).isTrue();
        }
        for (String other : new @Nullable String[] {null, "", "-a", ".a", "_a", "a b", "a/b", "가", longest + "a", "f".repeat(64), "F".repeat(64),
                "0123456789abcdef".repeat(4)}) {
            assertThat(HostKey.isLabel(other)).as("%s", other).isFalse();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5882")
    @Test
    @DisplayName("a registered key is open under its label and fingerprint; a closed one is keyed by its id")
    void aRegisteredKey() {
        HostKey key = HostKey.register(4, "build-01", "ssh-ed25519 AAAA", "f".repeat(64), "owner", DomainFixtures.NOW, "  ci  ");

        assertThat(key.id()).isEqualTo(4L);
        assertThat(key.labelKey()).isEqualTo("build-01");
        assertThat(key.fingerprintKey()).isEqualTo("f".repeat(64));
        assertThat(key.registeredAt()).isEqualTo(DomainFixtures.NOW);
        assertThat(key.revokedAt()).isNull();
        assertThat(key.note()).isEqualTo(TextRule.GRANT_NOTE.optional("  ci  "));
        assertThat(HostKey.register(4, "b", "k", "f", "owner", DomainFixtures.NOW, null).note()).isNull();
        assertThat(HostKey.closedKey(4)).isEqualTo("revoked:4");
    }
}
