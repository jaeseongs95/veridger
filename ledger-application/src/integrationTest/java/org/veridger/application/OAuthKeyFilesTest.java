// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;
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
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.OwnerOnly;
import org.veridger.application.support.ServiceAccounts;
import org.veridger.attestation.Ed25519Jws;
import org.veridger.database.repository.OAuthSigningKeyRepository;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.rule.OAuthKeyState;
import org.veridger.testplatform.database.StoredRows;

/**
 * OAP-16: the signing keys on disk and their reconciliation with the key table. A key directory is made (with its
 * parents) when missing; a key file without both lines, whose name is not the id of its key, or with an unreadable key
 * is refused; the key that signs can only be one that is loaded. At startup the active key on disk stays active, a
 * verify-only key on disk never signs again, and an empty key list is refused.
 */
@VeridgerKind("INT")
@LedgerServiceTest
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
class OAuthKeyFilesTest {

    private static InfrastructureException refusal(Runnable call) {
        Throwable failure = org.assertj.core.api.Assertions.catchThrowable(call::run);
        assertThat(failure).isInstanceOf(InfrastructureException.class);
        return (InfrastructureException) failure;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8429")
    @Test
    @DisplayName("OAP-16: a missing key directory is made with its parents and holds one new key, which a second start loads again")
    void missingDirectoryIsMade(@TempDir Path root) {
        OAuthKeyStore store = new OAuthKeyStore(ServiceAccounts.DEFAULT);
        Path keys = root.resolve("missing").resolve("keys");
        List<LoadedKey> first = store.prepareOnDisk(keys);
        assertThat(first).hasSize(1);
        assertThat(Files.isDirectory(keys)).isTrue();
        assertThat(new OAuthKeyStore(ServiceAccounts.DEFAULT).prepareOnDisk(keys, Set.of())).isEqualTo(first);
        assertThat(store.requireActiveSigningMaterial().keyId()).isEqualTo(first.getFirst().keyId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8430")
    @Test
    @DisplayName("OAP-16: a key file without both lines, named for another key or with an unreadable key is refused as an unusable "
            + "signing key")
    void brokenKeyFilesAreRefused(@TempDir Path root) throws Exception {
        Path source = root.resolve("source");
        LoadedKey good = new OAuthKeyStore(ServiceAccounts.DEFAULT).prepareOnDisk(source).getFirst();
        List<String> lines = Files.readAllLines(source.resolve(good.keyId() + ".ed25519"), StandardCharsets.UTF_8);

        // owner-only like the folders the store makes, so that the key file and not the folder is what is refused
        Path onlyPublic = OwnerOnly.directory(root.resolve("only-public"));
        OwnerOnly.file(onlyPublic.resolve(good.keyId() + ".ed25519"), lines.get(1) + "\n");
        Path renamed = OwnerOnly.directory(root.resolve("renamed"));
        OwnerOnly.file(renamed.resolve("0123456789abcdef0123456789abcdef.ed25519"), String.join("\n", lines));
        Path unreadable = OwnerOnly.directory(root.resolve("unreadable"));
        OwnerOnly.file(unreadable.resolve(good.keyId() + ".ed25519"), "private-pkcs8: !!!\n" + lines.get(1));

        for (Path directory : List.of(onlyPublic, renamed, unreadable)) {
            assertThat(refusal(() -> new OAuthKeyStore(ServiceAccounts.DEFAULT).prepareOnDisk(directory)).code())
                    .as(directory.getFileName().toString()).isEqualTo(InfrastructureCode.OAUTH_SIGNING_KEY_UNUSABLE);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8431")
    @Test
    @DisplayName("OAP-16: a key path that is a file is refused as unsafe storage")
    void keyPathThatIsAFile(@TempDir Path root) throws Exception {
        Path file = Files.writeString(root.resolve("keys"), "not a directory");
        assertThat(refusal(() -> new OAuthKeyStore(ServiceAccounts.DEFAULT).prepareOnDisk(file)).code()).isIn(
                InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE, InfrastructureCode.OAUTH_KEY_STORAGE_IO_ERROR);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8432")
    @Test
    @DisplayName("OAP-16: no key signs before one is loaded, an unknown key cannot be chosen, an in-memory key signs, and an unreadable "
            + "public key row cannot be published")
    void keyChoiceAndPublication() {
        OAuthKeyStore store = new OAuthKeyStore(ServiceAccounts.DEFAULT);
        assertThat(refusal(store::requireActiveSigningMaterial).code())
                .isEqualTo(InfrastructureCode.OAUTH_SIGNING_KEY_UNUSABLE);
        assertThat(refusal(() -> store.selectActiveKey("unknown")).code())
                .isEqualTo(InfrastructureCode.OAUTH_SIGNING_KEY_UNUSABLE);
        LoadedKey memory = store.installInMemory(Ed25519Jws.generateKeyPair());
        assertThat(store.requireActiveSigningMaterial().keyId()).isEqualTo(memory.keyId());
        store.selectActiveKey(memory.keyId());

        Instant created = Instant.parse("2026-11-01T00:00:00Z");
        assertThat(store.toJwks(List.of(new OAuthSigningKey(memory.keyId(), memory.publicKey(), OAuthKeyState.ACTIVE,
                created, null)))).extracting(OAuthKeyStore.JwkKey::kid).containsExactly(memory.keyId());
        assertThat(refusal(() -> store.toJwks(List.of(new OAuthSigningKey("k1", "AAAA", OAuthKeyState.ACTIVE, created,
                null)))).code()).isEqualTo(InfrastructureCode.INTEGRITY_VIOLATION);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8433")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
    @Test
    @DisplayName("OAP-16: a new key file beside the active key is recorded as verify-only, and of two active keys on disk one stays active")
    void newKeyBesideTheActiveOne(LedgerAppContext ctx, @TempDir Path keys, @TempDir Path other) throws Exception {
        OAuthKeyBootstrapService bootstrap = ctx.bean(OAuthKeyBootstrapService.class);
        OAuthKeyStore store = ctx.bean(OAuthKeyStore.class);
        OAuthSigningKeyRepository rows = ctx.bean(OAuthSigningKeyRepository.class);
        OAuthSigningKey active = OAuthFlows.installKey(ctx, keys);
        LoadedKey extra = new OAuthKeyStore(ServiceAccounts.DEFAULT).prepareOnDisk(other).getFirst();
        Path copied = keys.resolve(extra.keyId() + ".ed25519");
        Files.copy(other.resolve(extra.keyId() + ".ed25519"), copied);
        // a copy takes the entries its folder hands down (the read of a folder, which may run a file): the operator who puts a key
        // in the folder gives it the protection of a key file, as the store gives the keys it writes
        org.veridger.files.FileProtection.select(copied, fs -> new org.veridger.files.FileProtection.Acl(
                org.veridger.files.ProcessAccount.principal(fs), java.util.Set.of(org.veridger.files.ServicePrincipalAcl.principal(fs)),
                        true))
                .orElseThrow().settle(copied, false);

        assertThat(bootstrap.reconcileDatabase(store.prepareOnDisk(keys)).keyId()).isEqualTo(active.keyId());
        assertThat(rows.findByKeyId(extra.keyId()).orElseThrow().state()).isEqualTo(OAuthKeyState.VERIFY_ONLY);

        ctx.jdbc().sql("UPDATE oauth_signing_key SET key_state = 'ACTIVE' WHERE key_id = :kid")
                .param("kid", extra.keyId()).update();
        try {
            OAuthSigningKey chosen = bootstrap.reconcileDatabase(store.prepareOnDisk(keys));
            String demoted = chosen.keyId().equals(active.keyId()) ? extra.keyId() : active.keyId();
            assertThat(List.of(active.keyId(), extra.keyId())).contains(chosen.keyId());
            assertThat(rows.findByKeyId(chosen.keyId()).orElseThrow().state()).isEqualTo(OAuthKeyState.ACTIVE);
            assertThat(rows.findByKeyId(demoted).orElseThrow().state()).as("one active key only")
                    .isEqualTo(OAuthKeyState.VERIFY_ONLY);
        } finally {
            // a second active key must not stay in the shared database, also when the reconciliation failed
            ctx.jdbc().sql("UPDATE oauth_signing_key SET key_state = 'VERIFY_ONLY' WHERE key_id = :kid")
                    .param("kid", extra.keyId()).update();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8434")
    @Test
    @DisplayName("OAP-16: at startup the active key on disk stays active, a new key signs when only a verify-only key is on disk, and an "
            + "empty key list is refused")
    void reconciliation(LedgerAppContext ctx, @TempDir Path first, @TempDir Path second) {
        OAuthKeyBootstrapService bootstrap = ctx.bean(OAuthKeyBootstrapService.class);
        OAuthKeyStore store = ctx.bean(OAuthKeyStore.class);
        OAuthSigningKeyRepository rows = ctx.bean(OAuthSigningKeyRepository.class);

        OAuthSigningKey old = OAuthFlows.installKey(ctx, first);
        assertThat(bootstrap.reconcileDatabase(store.prepareOnDisk(first))).as("a restart with the same key")
                .isEqualTo(old);
        OAuthSigningKey current = OAuthFlows.installKey(ctx, second);
        assertThat(rows.findByKeyId(old.keyId()).orElseThrow().state()).isEqualTo(OAuthKeyState.VERIFY_ONLY);

        OAuthSigningKey next = bootstrap.reconcileDatabase(store.prepareOnDisk(first, bootstrap.retiredKeyIds()));
        assertThat(next.keyId()).as("the file of the key that signed is gone").isNotIn(old.keyId(), current.keyId());
        assertThat(next.state()).isEqualTo(OAuthKeyState.ACTIVE);
        assertThat(rows.findByKeyId(old.keyId()).orElseThrow().state()).isEqualTo(OAuthKeyState.VERIFY_ONLY);
        assertThat(rows.findByKeyId(current.keyId()).orElseThrow().state()).isEqualTo(OAuthKeyState.VERIFY_ONLY);

        Expect.refused(() -> bootstrap.reconcileDatabase(List.of()), "diskKeys", ValidationReason.REQUIRED);
        Expect.refused(() -> bootstrap.reconcileDatabase(null), "diskKeys", ValidationReason.REQUIRED);
    }
}
