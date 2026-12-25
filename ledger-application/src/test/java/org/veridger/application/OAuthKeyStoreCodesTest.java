// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthKeyStore;
import org.veridger.application.oauth.OAuthKeyStore.LoadedKey;
import org.veridger.application.support.OwnerOnly;
import org.veridger.application.support.ServiceAccounts;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.files.FileModes;

/**
 * OAW-18: the failures of the OAuth signing key store carry codes of their own, never the codes of the attachment storage, so an
 * operator who reads the code knows which key directory to look at.
 */
@VeridgerKind("UNIT")
class OAuthKeyStoreCodesTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1117")
    @Test
    @DisplayName("OAW-18 (a): no active key, an unknown active key, and key files that lack a line, are named for another key "
            + "or do not decode are OAUTH_SIGNING_KEY_UNUSABLE naming the key id; other lines of a key file are passed over")
    void oaw18_unusableKeys(@TempDir Path temp) throws IOException {
        OAuthKeyStore empty = new OAuthKeyStore(ServiceAccounts.DEFAULT);
        expect(empty::requireActiveSigningMaterial, InfrastructureCode.OAUTH_SIGNING_KEY_UNUSABLE, "oauth-active-key");
        expect(() -> empty.selectActiveKey("ok_unknown"), InfrastructureCode.OAUTH_SIGNING_KEY_UNUSABLE, "ok_unknown");

        Path keys = temp.resolve("oauth-keys");
        List<LoadedKey> loaded = new OAuthKeyStore(ServiceAccounts.DEFAULT).prepareOnDisk(keys);
        assertThat(loaded).hasSize(1);
        Path valid = keys.resolve(loaded.getFirst().keyId() + ".ed25519");
        String validText = Files.readString(valid, StandardCharsets.UTF_8);

        Path half = OwnerOnly.file(keys.resolve("ok_half.ed25519"), validText.lines().findFirst().orElseThrow() + "\n");
        expect(() -> new OAuthKeyStore(ServiceAccounts.DEFAULT).prepareOnDisk(keys), InfrastructureCode.OAUTH_SIGNING_KEY_UNUSABLE,
                "ok_half");
        Files.delete(half);

        Path renamed = OwnerOnly.file(keys.resolve("ok_renamed.ed25519"), validText);
        expect(() -> new OAuthKeyStore(ServiceAccounts.DEFAULT).prepareOnDisk(keys), InfrastructureCode.OAUTH_SIGNING_KEY_UNUSABLE,
                "ok_renamed");
        Files.delete(renamed);

        Path garbled = OwnerOnly.file(keys.resolve("ok_garbled.ed25519"), "private-pkcs8:%%%\npublic-x509:%%%\n");
        expect(() -> new OAuthKeyStore(ServiceAccounts.DEFAULT).prepareOnDisk(keys), InfrastructureCode.OAUTH_SIGNING_KEY_UNUSABLE,
                "ok_garbled");
        Files.delete(garbled);

        // a blank line and a line of other text between the two lines of the key are passed over
        List<String> keyLines = validText.lines().toList();
        Files.writeString(valid, keyLines.get(0) + "\n\n# kept by the operator\n" + keyLines.get(1) + "\n",
                StandardCharsets.UTF_8);
        OAuthKeyStore reloaded = new OAuthKeyStore(ServiceAccounts.DEFAULT);
        assertThat(reloaded.prepareOnDisk(keys)).extracting(LoadedKey::keyId).containsExactly(loaded.getFirst().keyId());
        assertThat(reloaded.requireActiveSigningMaterial().keyId()).isEqualTo(loaded.getFirst().keyId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1118")
    @Test
    @DisplayName("OAW-18 (b): a key directory that is a regular file is OAUTH_KEY_STORAGE_UNSAFE naming that it is not a "
            + "directory, also when other accounts may read the file; one that cannot be created (its parent is a file) is "
            + "OAUTH_KEY_STORAGE_IO_ERROR")
    void oaw18_unusableDirectory(@TempDir Path temp) throws IOException {
        Path file = Files.writeString(temp.resolve("not-a-directory"), "x", StandardCharsets.UTF_8);
        // where there are POSIX modes group and other may read the file: the refusal names the kind of the path before its access
        FileModes.apply(file, FileModes.WORLD_READABLE);

        expect(() -> new OAuthKeyStore(ServiceAccounts.DEFAULT).prepareOnDisk(file), InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE,
                "oauth key path is not a directory");
        assertThatThrownBy(() -> new OAuthKeyStore(ServiceAccounts.DEFAULT).prepareOnDisk(file.resolve("keys")))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.OAUTH_KEY_STORAGE_IO_ERROR));
    }

    private static void expect(ThrowingCallable call, InfrastructureCode code, String argument) {
        assertThatThrownBy(call).isInstanceOfSatisfying(InfrastructureException.class, failure -> {
            assertThat(failure.code()).isEqualTo(code);
            assertThat(failure.args()).containsExactly(argument);
        });
    }
}
