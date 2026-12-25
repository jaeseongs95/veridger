// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.support.LedgerDataJdbcTest;
import org.veridger.domain.model.OwnerPasskey;
import org.veridger.domain.model.PasskeyUser;

/** The passkeys of the owner and the owner as their user entity. They belong to the installation, not to a project. */
@VeridgerKind("INT")
@LedgerDataJdbcTest
class PasskeyRepositoryTest {

    private static final Instant T0 = Instant.parse("2026-12-10T09:00:00.654321Z");
    private static final String REGISTRAR = "cli:owner";
    private static final String FIRST_HANDLE = "handle-B";
    private static final String SECOND_HANDLE = "handle-C";

    @Autowired
    private PasskeyRepository passkeys;

    private OwnerPasskey passkey(String id, long count, Instant registeredAt) {
        OwnerPasskey passkey = new OwnerPasskey(id, "user-handle", "cHVibGljLWtleQ", count, 1, 1, 0, "usb,nfc", "YXR0ZXN0",
                "key " + id, "AABB-CCDD-EEFF-0011", REGISTRAR, registeredAt);
        passkeys.insert(passkey);
        return passkey;
    }

    private boolean advance(String id, long count) {
        return passkeys.advanceSignatureCount(id, count, T0.plusSeconds(60));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7452")
    @Test
    @DisplayName("a passkey reads back whole, live or revoked; once revoked it is no longer live and is still known")
    void aPasskeyReadsBackWhole() {
        OwnerPasskey stored = passkey("cred-1", 3, T0);

        assertThat(passkeys.find("cred-1")).contains(stored);
        assertThat(passkeys.findLive("cred-1")).contains(stored);
        passkeys.revoke("cred-1", "cli:owner", T0.plusSeconds(5));

        assertThat(passkeys.find("cred-1")).contains(stored);
        assertThat(passkeys.findLive("cred-1")).isEmpty();
        assertThat(passkeys.exists("cred-1")).isTrue();
        assertThat(passkeys.find("cred-2")).isEmpty();
        assertThat(passkeys.exists("cred-2")).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7453")
    @Test
    @DisplayName("the counter of a passkey refuses a negative count and a revoked or unknown passkey; a passkey without a counter "
            + "(both zero) passes without a change")
    void theCounterRefusals() {
        passkey("zero", 0, T0);
        passkey("ended", 1, T0);
        passkeys.revoke("ended", "cli:owner", T0);

        assertThat(advance("zero", -1)).isFalse();
        assertThat(advance("unknown", 5)).isFalse();
        assertThat(advance("ended", 5)).isFalse();
        assertThat(advance("zero", 0)).isTrue();
        assertThat(passkeys.find("zero").orElseThrow().signatureCount()).isZero();
        assertThat(advance("zero", 1)).as("a counter that starts counting").isTrue();
        assertThat(advance("zero", 0)).as("a counter that went back to zero").isFalse();
        assertThat(passkeys.findLive("zero").orElseThrow().signatureCount()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7454")
    @Test
    @DisplayName("the live passkeys are listed oldest first, a tie by credential id, and counted; revoking every live one closes them "
            + "and counts them once")
    void theLivePasskeys() {
        passkey("cred-b", 0, T0);
        passkey("cred-a", 0, T0);
        passkey("cred-c", 0, T0.minusSeconds(60));
        passkey("cred-d", 0, T0);
        passkeys.revoke("cred-d", "cli:owner", T0);

        assertThat(passkeys.findAllLive()).extracting(OwnerPasskey::credentialId).containsExactly("cred-c", "cred-a", "cred-b");
        assertThat(passkeys.countLive()).isEqualTo(3);
        assertThat(passkeys.revokeAllLive("cli:reset", T0.plusSeconds(1))).isEqualTo(3);
        assertThat(passkeys.revokeAllLive("cli:reset", T0.plusSeconds(2))).isZero();
        assertThat(passkeys.countLive()).isZero();
        assertThat(passkeys.findAllLive()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7455")
    @Test
    @DisplayName("the owner as user entity is absent until made, then found as the user and by its exact handle, with or without a "
            + "display name")
    void theOwnerAsUserEntity() {
        assertThat(passkeys.findUser()).isEmpty();
        PasskeyUser owner = new PasskeyUser(FIRST_HANDLE, "owner", null);
        passkeys.insertUser(owner);
        passkeys.insertUser(new PasskeyUser(SECOND_HANDLE, "second", "Second"));

        assertThat(passkeys.findUser()).contains(owner);
        assertThat(passkeys.findUserById(SECOND_HANDLE)).contains(new PasskeyUser(SECOND_HANDLE, "second", "Second"));
        assertThat(passkeys.findUserById("handle-b")).isEmpty();
    }
}
