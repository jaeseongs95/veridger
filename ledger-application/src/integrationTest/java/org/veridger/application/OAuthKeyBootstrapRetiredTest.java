// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthKeyBootstrapService;
import org.veridger.application.oauth.OAuthKeyStore;
import org.veridger.application.oauth.OAuthKeyStore.LoadedKey;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.database.repository.OAuthSigningKeyRepository;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.rule.OAuthKeyState;
import org.veridger.testplatform.database.StoredRows;

/**
 * OAP-08: the reconciliation of the signing keys at startup never brings a {@code RETIRED} key back. A key directory
 * that holds only retired keys is refused (the startup prepares a new key instead, see OAP-09). The state and the time of
 * the retired row do not change, and it stays out of the verifying keys.
 */
@VeridgerKind("INT")
@LedgerServiceTest
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
class OAuthKeyBootstrapRetiredTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8427")
    @Test
    @DisplayName("OAP-08: a key directory of retired keys is refused and the retired key stays retired")
    void retiredKeyIsNotRevived(LedgerAppContext ctx, @TempDir Path keys) {
        OAuthKeyStore keyStore = ctx.bean(OAuthKeyStore.class);
        OAuthKeyBootstrapService bootstrap = ctx.bean(OAuthKeyBootstrapService.class);
        OAuthSigningKeyRepository rows = ctx.bean(OAuthSigningKeyRepository.class);
        List<LoadedKey> disk = keyStore.prepareOnDisk(keys);
        OAuthSigningKey active = bootstrap.reconcileDatabase(disk);
        assertThat(active.state()).isEqualTo(OAuthKeyState.ACTIVE);

        ctx.jdbc().sql("UPDATE oauth_signing_key SET key_state = 'RETIRED', retired_at = created_at "
                + "WHERE key_id = :kid").param("kid", active.keyId()).update();
        OAuthSigningKey retired = rows.findByKeyId(active.keyId()).orElseThrow();

        assertThatThrownBy(() -> bootstrap.reconcileDatabase(disk))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.OAUTH_SIGNING_KEY_UNUSABLE));

        assertThat(rows.findByKeyId(active.keyId())).contains(retired);
        assertThat(bootstrap.listVerifyingKeys()).extracting(OAuthSigningKey::keyId).doesNotContain(active.keyId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8428")
    @Test
    @DisplayName("OAP-08: a retired key on disk beside a live one is neither promoted nor demoted; the live one signs")
    void retiredKeyBesideALiveOneStaysRetired(LedgerAppContext ctx, @TempDir Path first, @TempDir Path second) {
        OAuthKeyStore keyStore = ctx.bean(OAuthKeyStore.class);
        OAuthKeyBootstrapService bootstrap = ctx.bean(OAuthKeyBootstrapService.class);
        OAuthSigningKeyRepository rows = ctx.bean(OAuthSigningKeyRepository.class);
        LoadedKey old = keyStore.prepareOnDisk(first).getFirst();
        LoadedKey live = keyStore.prepareOnDisk(second).getFirst();
        bootstrap.reconcileDatabase(List.of(old));
        bootstrap.reconcileDatabase(List.of(live));
        assertThat(rows.findByKeyId(old.keyId()).orElseThrow().state()).isEqualTo(OAuthKeyState.VERIFY_ONLY);
        ctx.jdbc().sql("UPDATE oauth_signing_key SET key_state = 'RETIRED', retired_at = created_at "
                + "WHERE key_id = :kid").param("kid", old.keyId()).update();

        OAuthSigningKey chosen = bootstrap.reconcileDatabase(List.of(old, live));

        assertThat(chosen.keyId()).isEqualTo(live.keyId());
        assertThat(chosen.state()).isEqualTo(OAuthKeyState.ACTIVE);
        assertThat(rows.findByKeyId(old.keyId()).orElseThrow().state()).isEqualTo(OAuthKeyState.RETIRED);
    }
}
