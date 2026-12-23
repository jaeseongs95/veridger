// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.ProcessAccount;

/** Address file: the file the program writes and every client reads. */
@VeridgerKind("UNIT")
class AddressFileTest {

    @TempDir
    Path folder;

    private OwnerOnlyFiles files() throws IOException {
        return OwnerOnlyFiles.forFolder(folder, ProcessAccount.name().orElse(""));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2386")
    @Test
    @DisplayName("the address written is the address read; the secret is a new 256-bit value for every start and the text of the address never shows it")
    void roundTripAndRedaction() throws IOException {
        AddressFile file = new AddressFile(folder.resolve("address"));
        String secret = ResidentAddress.newSecret();
        ResidentAddress written = new ResidentAddress(5555, 4242, 1795307660377L, "1-100-200", secret);
        file.write(written, files());

        assertThat(file.read()).contains(written);
        assertThat(written.toString()).doesNotContain(secret).contains("5555").contains("4242");
        assertThat(ResidentAddress.newSecret()).isNotEqualTo(secret).hasSize(43);
        try (Stream<Path> names = Files.list(folder)) {
            assertThat(names).as("the temporary file of the write is gone").containsExactly(folder.resolve("address"));
        }
        file.write(new ResidentAddress(6666, 4243, 0, "1-100-200", ResidentAddress.newSecret()), files());
        assertThat(file.read().orElseThrow().port()).as("the new file replaced the old one").isEqualTo(6666);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2393")
    @Test
    @DisplayName("a file that is missing is no address; removeIfOwnedBy removes the file of this process only, never the one of a newer program")
    void missingAndOwnership() throws IOException {
        AddressFile file = new AddressFile(folder.resolve("address"));
        assertThat(file.read()).isEmpty();
        file.removeIfOwnedBy(1);

        file.write(new ResidentAddress(5555, 4242, 0, "b", ResidentAddress.newSecret()), files());
        file.removeIfOwnedBy(9999);
        assertThat(folder.resolve("address")).exists();
        file.removeIfOwnedBy(4242);
        assertThat(folder.resolve("address")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2391")
    @ParameterizedTest
    @ValueSource(strings = {
            "", "garbage", "port=1\n", "port=0\npid=1\nprocessStart=0\nbuild=b\nsecret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            "port=70000\npid=1\nprocessStart=0\nbuild=b\nsecret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            "port=x\npid=1\nprocessStart=0\nbuild=b\nsecret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            "port=80\npid=x\nprocessStart=0\nbuild=b\nsecret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            "port=80\npid=1\nprocessStart=0\nbuild=\nsecret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            "port=80\npid=1\nprocessStart=0\nbuild=b\nsecret=short",
            "port=80\npid=1\nprocessStart=0\nbuild=b\nsecret=not base64 at all!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!",
            "port=80\npid=1\nbuild=b\nsecret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            "port=80\npid=1\nprocessStart=0\nsecret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            "port=80\npid=1\nprocessStart=0\nbuild=b\n",
            "port\npid=1\nprocessStart=0\nbuild=b\nsecret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"})
    @DisplayName("a file that is not an address (empty, cut, a port or pid that is no number, a port out of range, no build, a secret of the wrong size or not base64, no start time, no secret, a name without a value) is no address and never an error: it is a stale file")
    void aFileThatIsNotAnAddressIsStale(String content) throws IOException {
        Path path = folder.resolve("address");
        Files.writeString(path, content, StandardCharsets.UTF_8);
        assertThat(new AddressFile(path).read()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2389")
    @Test
    @DisplayName("a line of a later version is ignored: the five known lines still make the address")
    void unknownLinesAreIgnored() throws IOException {
        String secret = ResidentAddress.newSecret();
        Path path = folder.resolve("address");
        Files.writeString(path, "port=81\nfuture=1\npid=2\nprocessStart=3\nbuild=b\nsecret=" + secret + "\n");
        assertThat(new AddressFile(path).read()).contains(new ResidentAddress(81, 2, 3, "b", secret));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2392")
    @Test
    @DisplayName("3.0.1 concurrent polling reads do not break atomic AddressFile replacement")
    void concurrentReadsDoNotBreakAtomicReplacement() throws Exception {
        AddressFile file = new AddressFile(folder.resolve("address"));
        OwnerOnlyFiles ownerFiles = files();
        file.write(new ResidentAddress(5000, 1000, 1L, "1-1-1", ResidentAddress.newSecret()), ownerFiles);
        AtomicBoolean done = new AtomicBoolean(false);

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<Integer> reader = pool.submit(() -> {
                int reads = 0;
                while (!done.get()) {
                    Optional<ResidentAddress> seen = file.read();
                    if (seen.isPresent()) {
                        assertThat(seen.orElseThrow().port()).isBetween(5000, 5050);
                        reads++;
                    }
                }
                return reads;
            });
            try {
                for (int i = 1; i <= 50; i++) {
                    file.write(new ResidentAddress(5000 + i, 1000 + i, i, "1-1-1", ResidentAddress.newSecret()), ownerFiles);
                }
            } finally {
                done.set(true);
            }
            assertThat(reader.get()).isGreaterThanOrEqualTo(0);
        }
        assertThat(file.read().orElseThrow().port()).isEqualTo(5050);
        try (Stream<Path> names = Files.list(folder)) {
            assertThat(names).containsExactly(folder.resolve("address"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2387")
    @Test
    @DisplayName("WCL-11: a reader that holds the address file open does not make the replacement fail: the write waits for it to let go (it lets go during the third pause of the write, on the clock of the test), then the new address is in place and no temporary file is left")
    void replacementWaitsForAReaderThatHoldsTheFileOpen() throws Exception {
        boolean refused = anOpenReaderBlocksReplacement();
        Path target = folder.resolve("address");
        FakeTicker ticker = new FakeTicker();
        AddressFile file = new AddressFile(target, AddressFile.MOVE_WAIT_LIMIT_MILLIS, AddressFile::replace, ticker);
        OwnerOnlyFiles ownerFiles = files();
        file.write(new ResidentAddress(5000, 1000, 1L, "1-1-1", ResidentAddress.newSecret()), ownerFiles);
        CountDownLatch opened = new CountDownLatch(1);
        CountDownLatch letGo = new CountDownLatch(1);
        CountDownLatch closed = new CountDownLatch(1);
        List<Long> pauses = new CopyOnWriteArrayList<>();
        // the bounds of 60 s only keep a broken write from hanging the build; the order of the events decides the case
        ticker.beforePause(() -> {
            pauses.add(ticker.elapsedMillis());
            if (pauses.size() == 3) {
                letGo.countDown();
                assertThat(closed.await(60, TimeUnit.SECONDS)).as("the reader let go").isTrue();
            }
        });

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> holder = pool.submit(() -> {
                try (InputStream open = Files.newInputStream(target)) {
                    opened.countDown();
                    assertThat(open.read()).isNotNegative();
                    assertThat(letGo.await(60, TimeUnit.SECONDS)).isTrue();
                }
                closed.countDown();
                return null;
            });
            assertThat(opened.await(60, TimeUnit.SECONDS)).isTrue();
            try {
                file.write(new ResidentAddress(6000, 2000, 2L, "1-1-2", ResidentAddress.newSecret()), ownerFiles);
            } finally {
                letGo.countDown();
            }
            holder.get(60, TimeUnit.SECONDS);
        }
        if (refused) {
            assertThat(pauses).as("refused while the reader held the file: pauses of 5, 10 and 20 ms").containsExactly(0L, 5L, 15L);
            assertThat(ticker.elapsedMillis()).as("the write after the third pause replaced the file").isEqualTo(35);
        } else {
            assertThat(pauses).as("a file system that lets an open file be replaced does not make the write wait").isEmpty();
        }
        assertThat(file.read().orElseThrow().port()).as("the new address replaced the old one").isEqualTo(6000);
        try (Stream<Path> names = Files.list(folder)) {
            assertThat(names).as("no temporary file is left").containsExactly(target);
        }
    }

    private static ResidentAddress anAddress(int port) {
        return new ResidentAddress(port, 1000L + port, 1L, "1-1-1", ResidentAddress.newSecret());
    }

    /** Whether this file system refuses to replace a file that a reader holds open (Windows does, POSIX does not). */
    private boolean anOpenReaderBlocksReplacement() throws IOException {
        Path probe = Files.createFile(folder.resolve("probe"));
        Path other = Files.createFile(folder.resolve("probe.other"));
        try (InputStream open = Files.newInputStream(probe)) {
            Files.move(other, probe, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            assertThat(open.read()).isEqualTo(-1);
            return false;
        } catch (AccessDeniedException blocked) {
            return true;
        } finally {
            Files.deleteIfExists(other);
            Files.deleteIfExists(probe);
        }
    }

    private void assertOnlyTheAddressFileIsLeft(Path target) throws IOException {
        try (Stream<Path> names = Files.list(folder)) {
            assertThat(names).as("no temporary file is left").containsExactly(target);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2388")
    @Test
    @DisplayName("a refusal of the replacement that goes away within the wait limit is waited out with growing pauses; the write then succeeds")
    void aRefusalThatGoesAwayIsWaitedOut() throws IOException {
        Path target = folder.resolve("address");
        AtomicInteger refusals = new AtomicInteger(4);
        AddressFile file = new AddressFile(target, AddressFile.MOVE_WAIT_LIMIT_MILLIS, (temporary, to) -> {
            if (refusals.getAndDecrement() > 0) {
                throw new AccessDeniedException(temporary.toString(), to.toString(), "held by a reader");
            }
            AddressFile.replace(temporary, to);
        });
        Files.writeString(target, "old");

        file.write(anAddress(5001), files());

        assertThat(refusals).as("the move was refused four times and then done").hasValue(-1);
        assertThat(new AddressFile(target).read().orElseThrow().port()).isEqualTo(5001);
        assertOnlyTheAddressFileIsLeft(target);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2390")
    @Test
    @DisplayName("a refusal that lasts beyond the wait limit is the error of the write after the limit (pauses of 5, 10, 20, 40 and 25 ms on the clock of the test: 100 ms), with the temporary file removed and the old file untouched")
    void aRefusalThatLastsFailsAfterTheLimit() throws IOException {
        Path target = folder.resolve("address");
        AtomicInteger attempts = new AtomicInteger();
        FakeTicker ticker = new FakeTicker();
        List<Long> pauses = new ArrayList<>();
        ticker.beforePause(() -> pauses.add(ticker.elapsedMillis()));
        AddressFile file = new AddressFile(target, 100, (temporary, to) -> {
            attempts.incrementAndGet();
            throw new AccessDeniedException(temporary.toString(), to.toString(), "held by a reader");
        }, ticker);
        Files.writeString(target, "old");

        assertThatThrownBy(() -> file.write(anAddress(5002), files())).isInstanceOf(AccessDeniedException.class);

        assertThat(ticker.elapsedMillis()).as("it waited the limit, and no more").isEqualTo(100);
        assertThat(pauses).as("pauses of 5, 10, 20, 40 and 25 ms (the rest of the limit), begun at").containsExactly(0L, 5L, 15L,
                35L, 75L);
        assertThat(attempts.get()).as("six tries").isEqualTo(6);
        assertThat(target).hasContent("old");
        assertOnlyTheAddressFileIsLeft(target);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5944")
    @Test
    @DisplayName("WCL-21: a read that Windows refuses for a moment, while the resident program moves a new file over the old one, is tried again after the waits of a replacement (5 and 10 ms on the clock of the test) and gives the address")
    void aReadRefusedForAMomentIsTriedAgain() throws IOException {
        Path target = folder.resolve("address");
        new AddressFile(target).write(anAddress(5005), files());
        AtomicInteger attempts = new AtomicInteger();
        FakeTicker ticker = new FakeTicker();
        List<Long> pauses = new ArrayList<>();
        ticker.beforePause(() -> pauses.add(ticker.elapsedMillis()));
        AddressFile file = new AddressFile(target, AddressFile.MOVE_WAIT_LIMIT_MILLIS, AddressFile::replace, ticker, path -> {
            if (attempts.incrementAndGet() <= 2) {
                throw new AccessDeniedException(path.toString(), null, "being replaced");
            }
            return Files.readString(path, StandardCharsets.UTF_8);
        });

        assertThat(file.read().orElseThrow().port()).isEqualTo(5005);

        assertThat(attempts).as("two refusals, then the read").hasValue(3);
        assertThat(pauses).as("pauses of 5 and 10 ms, begun at").containsExactly(0L, 5L);
        assertThat(ticker.elapsedMillis()).isEqualTo(15);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5945")
    @Test
    @DisplayName("WCL-21: a read refused beyond the wait limit is the error of the read after the limit (pauses of 5, 10, 20, 40 and 25 ms on the clock of the test: 100 ms)")
    void aReadRefusedBeyondTheLimitFails() {
        AtomicInteger attempts = new AtomicInteger();
        FakeTicker ticker = new FakeTicker();
        List<Long> pauses = new ArrayList<>();
        ticker.beforePause(() -> pauses.add(ticker.elapsedMillis()));
        AddressFile file = new AddressFile(folder.resolve("address"), 100, AddressFile::replace, ticker, path -> {
            attempts.incrementAndGet();
            throw new AccessDeniedException(path.toString(), null, "not ours");
        });

        assertThatThrownBy(file::read).isInstanceOf(AccessDeniedException.class);

        assertThat(ticker.elapsedMillis()).as("it waited the limit, and no more").isEqualTo(100);
        assertThat(pauses).as("pauses begun at").containsExactly(0L, 5L, 15L, 35L, 75L);
        assertThat(attempts).as("six tries").hasValue(6);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5946")
    @Test
    @DisplayName("WCL-21: an interrupted wait of a read ends the read with the refusal as the error and the interrupt kept")
    void anInterruptedReadWaitEndsTheRead() {
        AddressFile file = new AddressFile(folder.resolve("address"), AddressFile.MOVE_WAIT_LIMIT_MILLIS, AddressFile::replace,
                Ticker.SYSTEM, path -> {
                    Thread.currentThread().interrupt();
                    throw new AccessDeniedException(path.toString(), null, "being replaced");
                });
        try {
            assertThatThrownBy(file::read).isInstanceOf(AccessDeniedException.class)
                    .satisfies(failure -> assertThat(failure.getSuppressed()).hasAtLeastOneElementOfType(InterruptedException.class));
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            boolean _ = Thread.interrupted();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2384")
    @Test
    @DisplayName("a refusal while the target does not exist is no busy reader: it is the error at once, with no wait")
    void aRefusalWithoutATargetIsNotWaitedOut() throws IOException {
        Path target = folder.resolve("address");
        AtomicInteger attempts = new AtomicInteger();
        AddressFile file = new AddressFile(target, AddressFile.MOVE_WAIT_LIMIT_MILLIS, (temporary, to) -> {
            attempts.incrementAndGet();
            throw new AccessDeniedException(temporary.toString(), to.toString(), "no right on the folder");
        });

        assertThatThrownBy(() -> file.write(anAddress(5003), files())).isInstanceOf(AccessDeniedException.class);

        assertThat(attempts).hasValue(1);
        try (Stream<Path> names = Files.list(folder)) {
            assertThat(names).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2383")
    @Test
    @DisplayName("an interrupted wait ends the write with the refusal as the error, the interrupt kept and the temporary file removed")
    void anInterruptedWaitEndsTheWrite() throws IOException {
        Path target = folder.resolve("address");
        AddressFile file = new AddressFile(target, AddressFile.MOVE_WAIT_LIMIT_MILLIS, (temporary, to) -> {
            Thread.currentThread().interrupt();
            throw new AccessDeniedException(temporary.toString(), to.toString(), "held by a reader");
        });
        Files.writeString(target, "old");
        try {
            assertThatThrownBy(() -> file.write(anAddress(5004), files())).isInstanceOf(AccessDeniedException.class)
                    .satisfies(failure -> assertThat(failure.getSuppressed()).hasAtLeastOneElementOfType(InterruptedException.class));
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            boolean _ = Thread.interrupted();
        }
        assertOnlyTheAddressFileIsLeft(target);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2385")
    @Test
    @DisplayName("where an open reader blocks the replacement (Windows; the test is skipped elsewhere), a reader that holds the file open longer than the wait limit makes the write fail with AccessDeniedException; the temporary file is removed and the old address stays")
    void aReaderThatHoldsTheFileBeyondTheLimitFailsTheWrite() throws Exception {
        assumeTrue(anOpenReaderBlocksReplacement(), "the file system lets a file be replaced while it is open");
        Path target = folder.resolve("address");
        AddressFile file = new AddressFile(target, 150, AddressFile::replace);
        OwnerOnlyFiles ownerFiles = files();
        file.write(anAddress(5005), ownerFiles);
        CountDownLatch opened = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> holder = pool.submit(() -> {
                try (InputStream open = Files.newInputStream(target)) {
                    opened.countDown();
                    assertThat(open.read()).isNotNegative();
                    assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
                }
                return null;
            });
            assertThat(opened.await(10, TimeUnit.SECONDS)).isTrue();
            try {
                assertThatThrownBy(() -> file.write(anAddress(5006), ownerFiles)).isInstanceOf(AccessDeniedException.class);
            } finally {
                release.countDown();
            }
            holder.get(10, TimeUnit.SECONDS);
        }
        assertThat(file.read().orElseThrow().port()).as("the old address stays").isEqualTo(5005);
        assertOnlyTheAddressFileIsLeft(target);
    }
}
