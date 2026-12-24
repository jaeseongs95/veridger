// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.keys.HostKey;
import org.veridger.hook.keys.HostKeyStore;
import org.veridger.testing.Waits;
import org.veridger.testing.files.FaultFileSystem;

/**
 * The first calls for a server arrive together: a host runs tool calls in parallel, the resident program answers them in one
 * process, and a hook without it is a process of its own. The key file is created with CREATE_NEW and then written, so a call that
 * reads it between those two steps finds an empty file and is refused, and a call that comes second must not keep a key of its own.
 */
@VeridgerKind("UNIT")
@ExtendWith(HookExtension.class)
class HostKeyRaceTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1937")
    @Test
    @DisplayName("a first call for a server waits while another call of the same process is using the key store, before it touches the key folder, and then gets its key")
    void aCallWaitsForTheCallBeforeIt(TestWorkspace workspace) throws Exception {
        Path folder = workspace.root().resolve("one-process");
        HostKeyStore store = TestStores.open(folder);
        FutureTask<HostKey> second = new FutureTask<>(() -> store.load("ledger"));
        synchronized (store) {
            Thread waiting = Thread.ofPlatform().daemon().start(second);
            Waits.untilOrFail("the second call waits for the first", Duration.ofSeconds(10),
                    () -> waiting.getState() == Thread.State.BLOCKED);
            assertThat(folder).as("nothing is done before its turn").doesNotExist();
        }
        assertThat(second.get(60, TimeUnit.SECONDS).keyId()).isEqualTo(store.load("ledger").keyId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1936")
    @Test
    @DisplayName("HK-044 a program that finds no key file, and is overtaken by another program that makes it, signs with the key of that program: one key is left for the server")
    void theOvertakenProgramUsesTheKeyOfTheOther(TestWorkspace workspace) {
        Path folder = workspace.root().resolve("two-programs");
        HostKeyStore other = TestStores.open(folder);
        FaultFileSystem racing = new FaultFileSystem(FileSystems.getDefault())
                .before(FaultFileSystem.Operation.WRITE, _ -> other.load("ledger"));

        HostKey overtaken = TestStores.open(racing.wrap(folder)).load("ledger");

        assertThat(overtaken.keyId()).isEqualTo(other.load("ledger").keyId());
        assertThat(folder.toFile().list()).as("one key file").hasSize(1);
    }
}
