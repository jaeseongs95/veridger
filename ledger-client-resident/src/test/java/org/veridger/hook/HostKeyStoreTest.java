// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import org.veridger.hook.keys.KeyFileReader;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.keys.HostKey;
import org.veridger.hook.keys.HostKeyException;
import org.veridger.hook.keys.HostKeyException.Reason;
import org.veridger.hook.keys.HostKeyStore;
import org.veridger.hook.keys.KeyFolder;

/**
 * HK-058: the refusal reasons of the host key store that the call of the hook does not reach one by one (the HK-02x tests
 * go through the hook); every reason is the {@link HostKeyException} of {@link HostKeyStore#load}, and none carries key
 * material or a path.
 */
@VeridgerKind("UNIT")
class HostKeyStoreTest {

    /** The reason that the load of this server is refused with; fails if the load is not refused. */
    private static Reason reasonOf(HostKeyStore store, String server) {
        try {
            store.load(server);
        } catch (HostKeyException refused) {
            return refused.reason();
        }
        throw new AssertionError("the load was not refused");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1841")
    @Test
    @DisplayName("HK-058 a store without a key folder (neither the variable nor a home folder) refuses every load with FOLDER_UNAVAILABLE")
    void unconfiguredFolderIsRefused() {
        HostKeyStore store = new HostKeyStore(new KeyFolder.Unconfigured(), TestStores.USER, new KeyFileReader());
        assertThat(reasonOf(store, "ledger")).isEqualTo(Reason.FOLDER_UNAVAILABLE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1839")
    @Test
    @DisplayName("HK-058 a server that is empty or holds a line break is SERVER_INVALID, before the key folder is looked at or created")
    void invalidServerIsRefusedBeforeTheFolder(@TempDir Path temp) {
        Path keys = temp.resolve("keys");
        HostKeyStore store = TestStores.open(keys);
        assertThat(reasonOf(store, "")).isEqualTo(Reason.SERVER_INVALID);
        assertThat(reasonOf(store, "a\nb")).isEqualTo(Reason.SERVER_INVALID);
        assertThat(keys).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1844")
    @Test
    @DisplayName("HK-058 a key folder that cannot be created (its parent is a plain file) is IO_FAILED with the cause kept for the debug log")
    void uncreatableFolderIsIoFailed(@TempDir Path temp) throws IOException {
        Path parent = Files.writeString(temp.resolve("not-a-folder"), "plain file");
        HostKeyStore store = TestStores.open(parent.resolve("keys"));
        assertThatThrownBy(() -> store.load("ledger")).isInstanceOfSatisfying(HostKeyException.class, refused -> {
            assertThat(refused.reason()).isEqualTo(Reason.IO_FAILED);
            assertThat(refused.getCause()).isInstanceOf(IOException.class);
            assertThat(refused.getMessage()).isEqualTo("IO_FAILED");
        });
        assertThat(parent).hasContent("plain file");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1840")
    @Test
    @DisplayName("HK-058 a key file larger than any key file (16 KiB) is CORRUPT and is neither read whole nor replaced")
    void oversizedFileIsCorrupt(@TempDir Path temp) throws IOException {
        Path keys = temp.resolve("keys");
        HostKeyStore store = TestStores.open(keys);
        store.load("ledger");
        Path file;
        try (var files = Files.list(keys)) {
            file = files.findFirst().orElseThrow();
        }
        byte[] big = new byte[16 * 1024 + 1];
        java.util.Arrays.fill(big, (byte) 'a');
        Files.write(file, big);
        assertThat(reasonOf(TestStores.open(keys), "ledger")).isEqualTo(Reason.CORRUPT);
        assertThat(Files.readAllBytes(file)).isEqualTo(big);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1842")
    @Test
    @DisplayName("HK-058 an account name is needed for the ACL entry only: where the file system has ACLs and no account is named, a new key is refused with OWNER_UNKNOWN and nothing is left behind; an existing key is read all the same")
    void ownerUnknownWhereTheFileSystemHasAcls(@TempDir Path temp) {
        Assumptions.assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("acl"),
                "NOT_RUN: the default file system has no ACL attribute view");
        Path keys = temp.resolve("keys");
        HostKey existing = TestStores.open(keys).load("ledger");
        assertThat(new HostKeyStore(KeyFolder.of(keys), "", new KeyFileReader()).load("ledger").keyId()).isEqualTo(existing.keyId());
        assertThat(new HostKeyStore(KeyFolder.of(keys), null, new KeyFileReader()).load("ledger").keyId()).isEqualTo(existing.keyId());

        Path fresh = temp.resolve("fresh");
        assertThat(reasonOf(new HostKeyStore(KeyFolder.of(fresh), "", new KeyFileReader()), "ledger")).isEqualTo(Reason.OWNER_UNKNOWN);
        assertThat(reasonOf(new HostKeyStore(KeyFolder.of(fresh), null, new KeyFileReader()), "ledger")).isEqualTo(Reason.OWNER_UNKNOWN);
        assertThat(fresh).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1843")
    @Test
    @DisplayName("HK-058 where the file system has POSIX permissions the account name is not needed: a new key is made without it")
    void noAccountNeededWithPosixPermissions(@TempDir Path temp) {
        Assumptions.assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"),
                "NOT_RUN: the default file system has no POSIX attribute view");
        assertThat(new HostKeyStore(KeyFolder.of(temp.resolve("keys")), "", new KeyFileReader()).load("ledger").keyId()).hasSize(64);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1838")
    @Test
    @DisplayName("HK-058 loads of one server are one key and loads of two servers are two keys, in one store")
    void oneKeyPerServerInOneStore(@TempDir Path temp) {
        HostKeyStore store = TestStores.open(temp.resolve("keys"));
        assertThat(store.load("a").keyId()).isEqualTo(store.load("a").keyId()).isNotEqualTo(store.load("b").keyId());
        assertThat(store.load("a").server()).isEqualTo("a");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7906")
    @Test
    @DisplayName("a key is found by its fingerprint among the keys of all servers, past a file that is no key; a file that was copied to another name is no key either, and nothing is created")
    void aKeyIsFoundByItsFingerprint(@TempDir Path temp) throws IOException {
        Path keys = temp.resolve("keys");
        HostKeyStore store = TestStores.open(keys);
        assertThat(store.find("0".repeat(64))).isEmpty();
        assertThat(keys).doesNotExist();
        store.load("a");
        HostKey wanted = store.load("b");
        Files.writeString(keys.resolve("0.key"), "no key");

        assertThat(store.find(wanted.keyId()).map(HostKey::server)).contains("b");

        Files.move(keys.resolve(Attestations.keyFileName("b")), keys.resolve("copy.key"));
        assertThat(store.find(wanted.keyId())).isEmpty();
    }
}
