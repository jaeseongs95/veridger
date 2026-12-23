// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.keys.HostKey;
import org.veridger.hook.keys.HostKeyException;
import org.veridger.hook.keys.HostKeyStore;

/**
 * the resident program answers several calls at once in one process, and the first calls for a
 * server arrive together (a host runs tool calls in parallel). The store creates the key file with CREATE_NEW and writes it;
 * a call that read the file between those two steps used to find an empty file and the call was denied
 * ({@code HOST_KEY_UNAVAILABLE}): the ceiling that {@code KeyFileWriter} names, which was tolerable when every call was a
 * process of its own and is not in a program that serves them all. Every one of the calls must get the key.
 */
@VeridgerKind("UNIT")
@ExtendWith(HookExtension.class)
class HostKeyRaceTest {

    private static final int THREADS = 12;
    private static final int ROUNDS = 150;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1937")
    @Test
    @DisplayName("first calls for one server at the same moment in one process all get the same key, in 150 rounds of 12 calls (none is refused because it read the file of a call that was still writing it)")
    void concurrentFirstCallsAllGetTheKey(TestWorkspace workspace) throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(THREADS)) {
            for (int round = 0; round < ROUNDS; round++) {
                Path folder = workspace.root().resolve("race-" + round);
                HostKeyStore store = TestStores.open(folder);
                CyclicBarrier ready = new CyclicBarrier(THREADS);
                List<Future<HostKey>> loads = new ArrayList<>();
                for (int i = 0; i < THREADS; i++) {
                    loads.add(pool.submit(() -> {
                        ready.await();
                        return store.load("ledger");
                    }));
                }
                List<String> keys = new ArrayList<>();
                for (Future<HostKey> load : loads) {
                    keys.add(publicKeyOf(round, load));
                }
                assertThat(keys).as("round " + round).allSatisfy(key -> assertThat(key).isEqualTo(keys.getFirst()));
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1936")
    @Test
    @DisplayName("HK-044 stores of separate programs on one folder (CREATE_NEW): only one key file is left, every load that succeeds got the key of that file, the only refusal is the documented window of a file that is still being written, and every program signs with the same key after it")
    void separateStoresLeaveOneKey(TestWorkspace workspace) throws Exception {
        int stores = 8;
        try (ExecutorService pool = Executors.newFixedThreadPool(stores)) {
            for (int round = 0; round < 40; round++) {
                Path folder = workspace.root().resolve("programs-" + round);
                CyclicBarrier ready = new CyclicBarrier(stores);
                List<Future<HostKey>> loads = new ArrayList<>();
                for (int i = 0; i < stores; i++) {
                    HostKeyStore own = TestStores.open(folder);
                    loads.add(pool.submit(() -> {
                        ready.await();
                        return own.load("ledger");
                    }));
                }
                List<String> published = new ArrayList<>();
                for (Future<HostKey> load : loads) {
                    try {
                        published.add(load.get().keyId());
                    } catch (ExecutionException failure) {
                        assertThat(failure.getCause()).as("round " + round).isInstanceOfSatisfying(HostKeyException.class,
                                refused -> assertThat(refused.reason()).isEqualTo(HostKeyException.Reason.CORRUPT));
                    }
                }
                assertThat(published).as("round " + round + ": at least the winner got the key").isNotEmpty();
                try (java.util.stream.Stream<Path> files = java.nio.file.Files.list(folder)) {
                    assertThat(files.toList()).as("round " + round + ": one key file").hasSize(1);
                }
                String settled = TestStores.open(folder).load("ledger").keyId();
                assertThat(published).as("round " + round).allSatisfy(key -> assertThat(key).isEqualTo(settled));
            }
        }
    }

    private static String publicKeyOf(int round, Future<HostKey> load) throws InterruptedException, IOException {
        try {
            return load.get().info().publicKey();
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof HostKeyException refused) {
                throw new AssertionError("round " + round + ": a first call was refused: " + refused.reason(), refused);
            }
            throw new IOException(failure.getCause());
        }
    }
}
