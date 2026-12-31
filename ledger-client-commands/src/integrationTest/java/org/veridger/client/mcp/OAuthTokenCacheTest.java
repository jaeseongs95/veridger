// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.UserPrincipal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ProcessUser;
import org.veridger.files.AclAccess;
import org.veridger.files.FileKind;
import org.veridger.files.FileLocks;
import org.veridger.files.FileProtection;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.WellKnownAccounts;
import org.veridger.testing.Waits;
import tools.jackson.databind.json.JsonMapper;

/**
 * The credential cache itself, folder by folder and file by file: what it makes, what it keeps and what it refuses. The account of
 * the process is the owner of the temporary home that the test makes, so the checks of the owner do not depend on whether the test
 * runs elevated; {@link FileProtection.Unprotected} makes the folders and files with no ACL of their own, so that the branch for a
 * file system with POSIX permissions (home owned by the account, {@code ~/.veridger} private) runs on every host.
 */
@VeridgerKind("INT")
class OAuthTokenCacheTest {

    private static final String RESOURCE = "https://mcp.example/mcp";
    private static final String ISSUER = "https://issuer.example";

    @TempDir
    Path root;

    private Path home;
    private Path directory;
    private final ProcessUser ownerOfHome = _ -> Files.getOwner(home);

    @BeforeEach
    void makeTheHome() throws IOException {
        home = Files.createDirectory(root.resolve("home"));
        directory = home.resolve(".veridger").resolve("oauth");
    }

    private OAuthTokenCache cache(UnaryOperator<FileProtection> protectionOf) {
        return new OAuthTokenCache(JsonMapper.builder().build(), ownerOfHome, directory, WellKnownAccounts.host(),
                protectionOf, OAuthTokenCache.LOCK_WAIT);
    }

    /** A cache of a file system with POSIX permissions, as far as the cache can tell: no entries of its own, the owner judged. */
    private OAuthTokenCache plainCache() {
        return cache(_ -> new FileProtection.Unprotected());
    }

    private static OAuthTokenCache.Entry entry(String clientId, String accessToken) {
        return new OAuthTokenCache.Entry(RESOURCE, RESOURCE, ISSUER, clientId, "http://127.0.0.1:1/callback",
                "https://issuer.example/token", accessToken, "refresh", 1000L);
    }

    private List<Path> files(String prefix) throws IOException {
        try (Stream<Path> entries = Files.list(directory)) {
            return entries.filter(path -> path.getFileName().toString().startsWith(prefix)).toList();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9275")
    @Test
    @DisplayName("a record is written, read back and replaced; the record of a replaced registration is deleted, and the secrets stay out of toString")
    void writesReadsAndReplaces() throws IOException {
        OAuthTokenCache cache = plainCache();
        assertThat(cache.directory()).isEqualTo(directory.toAbsolutePath().normalize());

        try (OAuthTokenCache.Locked locked = cache.lock(RESOURCE, RESOURCE, ISSUER)) {
            assertThat(locked.read()).isEmpty();
            OAuthTokenCache.Entry first = entry("client-1", "access-1");
            locked.write(first);
            assertThat(locked.read()).hasValueSatisfying(read -> {
                assertThat(read.clientId()).isEqualTo("client-1");
                assertThat(read.accessToken()).isEqualTo("access-1");
                assertThat(read.refreshToken()).isEqualTo("refresh");
                assertThat(read.expiresAtEpochMillis()).isEqualTo(1000L);
                assertThat(read.requestedResource()).isEqualTo(RESOURCE);
                assertThat(read.resource()).isEqualTo(RESOURCE);
                assertThat(read.issuer()).isEqualTo(ISSUER);
                assertThat(read.redirectUri()).isEqualTo("http://127.0.0.1:1/callback");
                assertThat(read.tokenEndpoint()).isEqualTo("https://issuer.example/token");
                assertThat(read.toString()).doesNotContain("access-1").doesNotContain("refresh");
            });
            assertThat(files("token-")).hasSize(1);

            locked.write(entry("client-1", "access-1b"));
            assertThat(files("token-")).as("the same registration is written over itself").hasSize(1);

            locked.write(entry("client-2", "access-2"));
            assertThat(files("token-")).as("the record of the replaced registration is deleted").hasSize(1);
            assertThat(locked.read()).hasValueSatisfying(read -> assertThat(read.accessToken()).isEqualTo("access-2"));
        }
        assertThat(files("index-")).hasSize(1);
        assertThat(files("lock-")).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9276")
    @Test
    @DisplayName("invalidate deletes the record and its index, and does nothing when there is none or the index names no registration")
    void invalidateDeletesTheRecord() throws IOException {
        OAuthTokenCache cache = plainCache();

        try (OAuthTokenCache.Locked locked = cache.lock(RESOURCE, RESOURCE, ISSUER)) {
            locked.invalidate();
            locked.write(entry("client-1", "access-1"));
            assertThat(files("token-")).hasSize(1);

            locked.invalidate();

            assertThat(files("token-")).isEmpty();
            assertThat(files("index-")).isEmpty();
            assertThat(locked.read()).isEmpty();

            locked.write(entry("client-1", "access-1"));
            Files.writeString(files("index-").getFirst(), "{\"client_id\":\" \"}");
            locked.invalidate();
            assertThat(files("index-")).as("an index without a registration is deleted").isEmpty();
            assertThat(files("token-")).as("and the record it did not name is left").hasSize(1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9277")
    @Test
    @DisplayName("a record that does not match the identity it is written for, or lacks what a sign-in needs, is refused and nothing is written")
    void writeRefusesAMismatchedOrIncompleteRecord() throws IOException {
        OAuthTokenCache cache = plainCache();
        String other = "https://other.example/mcp";
        List<OAuthTokenCache.Entry> refused = List.of(
                new OAuthTokenCache.Entry(other, RESOURCE, ISSUER, "c", "r", "t", "a", "x", 1L),
                new OAuthTokenCache.Entry(RESOURCE, other, ISSUER, "c", "r", "t", "a", "x", 1L),
                new OAuthTokenCache.Entry(RESOURCE, RESOURCE, other, "c", "r", "t", "a", "x", 1L),
                new OAuthTokenCache.Entry(RESOURCE, RESOURCE, ISSUER, "", "r", "t", "a", "x", 1L),
                new OAuthTokenCache.Entry(RESOURCE, RESOURCE, ISSUER, " ", "r", "t", "a", "x", 1L),
                new OAuthTokenCache.Entry(RESOURCE, RESOURCE, ISSUER, "c", "", "t", "a", "x", 1L),
                new OAuthTokenCache.Entry(RESOURCE, RESOURCE, ISSUER, "c", "r", " ", "a", "x", 1L),
                new OAuthTokenCache.Entry(RESOURCE, RESOURCE, ISSUER, "c", "r", "t", "", "x", 1L),
                new OAuthTokenCache.Entry(RESOURCE, RESOURCE, ISSUER, "c", " ", "t", "a", "x", 1L),
                new OAuthTokenCache.Entry(RESOURCE, RESOURCE, ISSUER, "c", "r", "", "a", "x", 1L),
                new OAuthTokenCache.Entry(RESOURCE, RESOURCE, ISSUER, "c", "r", "t", " ", "x", 1L));

        try (OAuthTokenCache.Locked locked = cache.lock(RESOURCE, RESOURCE, ISSUER)) {
            for (OAuthTokenCache.Entry entry : refused) {
                assertThatThrownBy(() -> locked.write(entry)).isInstanceOf(IOException.class)
                        .hasMessageContaining("does not match");
            }
            assertThat(files("token-")).isEmpty();
            assertThat(files("index-")).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9278")
    @Test
    @DisplayName("a record that cannot be used is no cache hit: a damaged index, an index without a registration, a missing or damaged record, a record of another identity or without a token")
    void readIgnoresUnusableRecords() throws IOException {
        OAuthTokenCache cache = plainCache();

        try (OAuthTokenCache.Locked locked = cache.lock(RESOURCE, RESOURCE, ISSUER)) {
            locked.write(entry("client-1", "access-1"));
            Path index = files("index-").getFirst();
            Path token = files("token-").getFirst();
            String good = Files.readString(token);
            String goodIndex = Files.readString(index);

            Files.writeString(index, "not json");
            assertThat(locked.read()).as("a damaged index").isEmpty();
            Files.writeString(index, "{\"client_id\":\"\"}");
            assertThat(locked.read()).as("an index without a registration").isEmpty();
            Files.writeString(index, "{}");
            assertThat(locked.read()).as("an index that names no registration").isEmpty();
            Files.writeString(index, "{\"client_id\":\"client-other\"}");
            assertThat(locked.read()).as("an index that names a record that is not there").isEmpty();
            Files.writeString(index, "null");
            assertThat(locked.read()).as("an index that is null").isEmpty();

            Files.writeString(index, goodIndex);
            assertThat(locked.read()).isPresent();
            Files.writeString(token, "not json");
            assertThat(locked.read()).as("a damaged record").isEmpty();
            Map<String, List<String>> unusable = Map.of("requested_resource", List.of("\"https://x.example\""),
                    "resource", List.of("\"https://x.example\""), "issuer", List.of("\"https://x.example\""),
                    "client_id", List.of("\"client-9\""), "access_token", List.of("null", "\" \""),
                    "token_endpoint", List.of("null", "\" \""), "redirect_uri", List.of("null", "\" \""));
            for (Map.Entry<String, List<String>> field : unusable.entrySet()) {
                for (String value : field.getValue()) {
                    String record = good.replaceFirst("\"" + field.getKey() + "\":\"[^\"]*\"", "\"" + field.getKey() + "\":" + value);
                    assertThat(record).isNotEqualTo(good);
                    Files.writeString(token, record);
                    assertThat(locked.read()).as("a record whose %s is %s", field.getKey(), value).isEmpty();
                }
            }
            Files.writeString(token, "null");
            assertThat(locked.read()).as("a record that is null").isEmpty();

            Files.writeString(token, good);
            assertThat(locked.read()).as("and the good record is read again").isPresent();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9279")
    @Test
    @DisplayName("a record of exactly 64 KiB is read, and one byte more is refused rather than read")
    void anOversizedRecordIsRefused() throws IOException {
        OAuthTokenCache cache = plainCache();

        try (OAuthTokenCache.Locked locked = cache.lock(RESOURCE, RESOURCE, ISSUER)) {
            locked.write(entry("client-1", "access-1"));
            Path index = files("index-").getFirst();
            String good = Files.readString(index);
            Files.writeString(index, good + " ".repeat(64 * 1024 - good.length()));
            assertThat(locked.read()).isPresent();
            Files.writeString(index, good + " ".repeat(64 * 1024 + 1 - good.length()));

            assertThatThrownBy(locked::read).isInstanceOf(IOException.class).hasMessageContaining("size is invalid");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9280")
    @Test
    @DisplayName("the lock is held by one holder at a time, whoever asks for it in the process, and close can be called again")
    void theLockIsExclusive() throws Exception {
        OAuthTokenCache cache = plainCache();
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<OAuthTokenCache.Locked> second;
            AtomicReference<@Nullable Thread> asking = new AtomicReference<>();
            OAuthTokenCache.Locked first = cache.lock(RESOURCE, RESOURCE, ISSUER);
            try (first) {
                second = pool.submit(() -> {
                    asking.set(Thread.currentThread());
                    return cache.lock(RESOURCE, RESOURCE, ISSUER);
                });

                Waits.untilOrFail("the second holder waits for the lock", Waits.STUCK, () -> {
                    Thread thread = asking.get();
                    return thread != null && OAuthAccessTokenProviderTest.waitsForAFileLock(thread);
                });
                assertThat(second).isNotDone();
            }
            // released at the end of the try; this close finds it released and does nothing
            first.close();
            try (OAuthTokenCache.Locked acquired = second.get(Waits.STUCK.toSeconds(), TimeUnit.SECONDS)) {
                assertThat(acquired).isNotNull();
            }
        }
        try (OAuthTokenCache.Locked again = cache.lock(RESOURCE, RESOURCE, ISSUER)) {
            assertThat(again).as("the lock is free again once it was released").isNotNull();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9727")
    @Test
    @DisplayName("a sign-in waits for the lock only so long: past its limit the lock is refused as busy, naming the lock file, and the holder keeps it")
    void theWaitForTheLockHasALimit() throws Exception {
        OAuthTokenCache hurried = new OAuthTokenCache(JsonMapper.builder().build(), ownerOfHome, directory, WellKnownAccounts.host(),
                _ -> new FileProtection.Unprotected(), Duration.ofMillis(300));
        try (OAuthTokenCache.Locked held = hurried.lock(RESOURCE, RESOURCE, ISSUER)) {
            try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
                Future<OAuthTokenCache.Locked> second = pool.submit(() -> hurried.lock(RESOURCE, RESOURCE, ISSUER));
                assertThatThrownBy(() -> second.get(30, TimeUnit.SECONDS)).hasCauseInstanceOf(FileLocks.Busy.class)
                        .rootCause().hasMessageContaining(".lck").hasMessageContaining("300 ms");
            }
            assertThat(held.read()).as("the holder still holds and reads").isEmpty();
        }
        assertThat(OAuthTokenCache.LOCK_WAIT).as("longer than the browser login a holder may wait for").isGreaterThan(Duration.ofMinutes(5));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9281")
    @Test
    @DisplayName("a thread that is interrupted while it waits for the lock stops waiting, keeps its interrupt and reports an IOException")
    void waitingForTheLockCanBeInterrupted() throws Exception {
        OAuthTokenCache cache = plainCache();
        AtomicReference<@Nullable Throwable> failure = new AtomicReference<>();
        AtomicReference<@Nullable Boolean> interrupted = new AtomicReference<>();
        try (OAuthTokenCache.Locked held = cache.lock(RESOURCE, RESOURCE, ISSUER)) {
            Thread waiting = new Thread(() -> {
                try {
                    cache.lock(RESOURCE, RESOURCE, ISSUER).close();
                } catch (IOException e) {
                    failure.set(e);
                    interrupted.set(Thread.currentThread().isInterrupted());
                }
            });
            waiting.start();
            // an earlier interrupt would hit the file work before the wait and end it in another way
            Waits.untilOrFail("the thread waits for the lock", Waits.STUCK,
                    () -> OAuthAccessTokenProviderTest.waitsForAFileLock(waiting));

            waiting.interrupt();
            waiting.join(Waits.STUCK.toMillis());

            assertThat(waiting.isAlive()).isFalse();
            assertThat(held).isNotNull();
        }
        assertThat(failure.get()).isInstanceOf(IOException.class).hasMessageContaining("interrupted while waiting for the lock");
        assertThat(interrupted.get()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9282")
    @Test
    @DisplayName("the home must be a directory the account owns where the file system has POSIX permissions; one that another account owns or that is not a directory is refused and nothing is made")
    void aHomeThatIsNotTheAccountsIsRefused() throws IOException {
        UserPrincipal stranger = () -> "stranger";
        OAuthTokenCache another = new OAuthTokenCache(JsonMapper.builder().build(), _ -> stranger, directory,
                WellKnownAccounts.host(), _ -> new FileProtection.Unprotected(), OAuthTokenCache.LOCK_WAIT);
        assertThatThrownBy(() -> lockExpectingFailure(another)).isInstanceOf(IOException.class)
                .hasMessageContaining("home directory is unsafe");
        assertThat(home.resolve(".veridger")).doesNotExist();

        Path fileHome = Files.createFile(root.resolve("file-home"));
        OAuthTokenCache notADirectory = new OAuthTokenCache(JsonMapper.builder().build(), ownerOfHome,
                fileHome.resolve(".veridger").resolve("oauth"), WellKnownAccounts.host(),
                _ -> new FileProtection.Unprotected(), OAuthTokenCache.LOCK_WAIT);
        assertThatThrownBy(() -> lockExpectingFailure(notADirectory)).isInstanceOf(IOException.class)
                .hasMessageContaining("home directory is unsafe");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9283")
    @Test
    @DisplayName("a folder at the top of the file system has no home, so there is no cache, on either kind of file system")
    void aFolderWithoutAHomeIsRefused() throws IOException {
        Path top = root.getRoot();
        UserPrincipal owner = Files.getOwner(home);
        OAuthTokenCache plain = new OAuthTokenCache(JsonMapper.builder().build(), ownerOfHome, top, WellKnownAccounts.host(),
                _ -> new FileProtection.Unprotected(), OAuthTokenCache.LOCK_WAIT);
        OAuthTokenCache acl = new OAuthTokenCache(JsonMapper.builder().build(), ownerOfHome, top.resolve("oauth"),
                WellKnownAccounts.host(), _ -> new FileProtection.Acl(owner), OAuthTokenCache.LOCK_WAIT);

        assertThatThrownBy(() -> lockExpectingFailure(plain)).isInstanceOf(IOException.class)
                .hasMessageContaining("home directory is unavailable");
        assertThatThrownBy(() -> lockExpectingFailure(acl)).isInstanceOf(IOException.class)
                .hasMessageContaining("home directory is unavailable");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9284")
    @Test
    @DisplayName("a cache folder or a lock that is not what the cache makes (a file for a folder, a folder for the lock file) is refused")
    void somethingElseInPlaceOfTheCacheIsRefused() throws IOException {
        Files.createDirectories(directory.getParent());
        Files.writeString(directory, "a file where the folder should be");
        OAuthTokenCache fileForFolder = plainCache();
        assertThatThrownBy(() -> lockExpectingFailure(fileForFolder)).isInstanceOf(IOException.class)
                .hasMessageContaining("not a private directory");
        Files.delete(directory);
        Files.createDirectory(directory);

        OAuthTokenCache cache = plainCache();
        try (OAuthTokenCache.Locked locked = cache.lock(RESOURCE, RESOURCE, ISSUER)) {
            assertThat(locked).isNotNull();
        }
        Path lock = files("lock-").getFirst();
        Files.delete(lock);
        Files.createDirectory(lock);

        assertThatThrownBy(() -> lockExpectingFailure(cache)).isInstanceOf(IOException.class)
                .hasMessageContaining("not a private regular file");
    }

    /** A protection of the kind that has no entries of its own, whose answers are the ones that {@code answer} gives, else the plain ones. */
    private static UnaryOperator<FileProtection> answering(String method, Object answer) {
        FileProtection plain = new FileProtection.Unprotected();
        return _ -> mock(FileProtection.Unprotected.class, invocation ->
                method.equals(invocation.getMethod().getName()) ? answer
                        : invocation.getMethod().invoke(plain, invocation.getArguments()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9285")
    @Test
    @DisplayName("a path of the cache that another account can reach is refused, and so is one that cannot be settled as private")
    void anExposedPathIsRefused() {
        FileProtection.Exposure exposure = new FileProtection.Exposure.PosixMode("rw-r-----");

        OAuthTokenCache cannotSettle = cache(answering("settle", Optional.of(exposure)));
        OAuthTokenCache exposed = cache(answering("openExposure", Optional.of(exposure)));

        assertThatThrownBy(() -> lockExpectingFailure(cannotSettle))
                .isInstanceOf(IOException.class).hasMessageContaining("not private");
        assertThat(home.resolve(".veridger")).as("what was made and stays exposed is deleted again").doesNotExist();

        assertThatThrownBy(() -> lockExpectingFailure(exposed))
                .isInstanceOf(IOException.class).hasMessageContaining("outside the current account");
    }

    /**
     * A protection that answers as {@code real} does, and that creates the next missing folder of the cache (with the attributes
     * of {@code real}) when the cache asks for the attributes of a folder. That is another process that creates the folder
     * between the moment this one finds it missing and the moment this one creates it.
     */
    private UnaryOperator<FileProtection> racing(FileProtection real) {
        return _ -> mock(real.getClass(), invocation -> {
            if ("directoryAttributes".equals(invocation.getMethod().getName())) {
                for (Path folder : List.of(directory.getParent(), directory)) {
                    if (!Files.exists(folder)) {
                        Files.createDirectory(folder, real.directoryAttributes());
                        break;
                    }
                }
            }
            return invocation.getMethod().invoke(real, invocation.getArguments());
        });
    }

    /** Locks where the cache must refuse; a lock that it gives after all is let go again. */
    private static void lockExpectingFailure(OAuthTokenCache cache) throws IOException {
        try (var _ = cache.lock(RESOURCE, RESOURCE, ISSUER)) {
            throw new AssertionError("the cache was locked instead of refused");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9286")
    @Test
    @DisplayName("a folder that another process made between the check and the creation is used when it is the folder the cache needs, and judged like any other")
    void aRaceForTheFolderIsAccepted() throws IOException {
        UnaryOperator<FileProtection> racing = racing(new FileProtection.Unprotected());

        try (OAuthTokenCache.Locked locked = cache(racing).lock(RESOURCE, RESOURCE, ISSUER)) {
            assertThat(locked).isNotNull();
        }
        assertThat(directory).isDirectory();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9287")
    @Test
    @DisplayName("on a file system with ACLs a folder that another process made between the check and the creation is used when it is safe")
    void aRaceForTheFolderIsAcceptedWithAcls() throws IOException {
        assumeTrue(FileKind.of(root) == FileKind.ACL, "needs a file system with ACLs");
        UserPrincipal owner = Files.getOwner(home);
        AclAccess.set(home, ServicePrincipalAcl.ownerOnly(owner, true));
        UnaryOperator<FileProtection> racing = racing(new FileProtection.Acl(owner));

        try (OAuthTokenCache.Locked locked = cache(racing).lock(RESOURCE, RESOURCE, ISSUER)) {
            locked.write(entry("client-1", "access-1"));
            assertThat(locked.read()).isPresent();
        }
        assertThat(directory).isDirectory();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9288")
    @Test
    @DisplayName("on a file system with ACLs a folder above the cache that is not a directory, or that an account other than the account, the system and the administrators owns, is refused")
    void aclAncestorsAreJudged() throws IOException {
        assumeTrue(FileKind.of(root) == FileKind.ACL, "needs a file system with ACLs");
        UserPrincipal owner = Files.getOwner(home);
        // a home as Windows makes one: only the account, the system and the administrators (what this test checks is not the ACL)
        AclAccess.set(home, ServicePrincipalAcl.ownerOnly(owner, true));
        UnaryOperator<FileProtection> acl = _ -> new FileProtection.Acl(owner);

        Files.createFile(home.resolve(".veridger"));
        OAuthTokenCache parentIsAFile = cache(acl);
        assertThatThrownBy(() -> lockExpectingFailure(parentIsAFile)).isInstanceOf(IOException.class)
                .hasMessageContaining("link or not a directory");

        Path fileAsHome = Files.createFile(root.resolve("file-home"));
        OAuthTokenCache homeIsAFile = new OAuthTokenCache(JsonMapper.builder().build(), ownerOfHome,
                fileAsHome.resolve(".veridger").resolve("oauth"), WellKnownAccounts.host(), acl, OAuthTokenCache.LOCK_WAIT);
        assertThatThrownBy(() -> lockExpectingFailure(homeIsAFile)).isInstanceOf(IOException.class)
                .hasMessageContaining("link or not a directory");

        UserPrincipal stranger = () -> "NOBODY\\stranger";
        WellKnownAccounts nobody = account -> "NOBODY\\" + account.name();
        Path otherHome = Files.createDirectories(root.resolve("other-home"));
        OAuthTokenCache foreignOwner = new OAuthTokenCache(JsonMapper.builder().build(), ignored -> stranger,
                otherHome.resolve(".veridger").resolve("oauth"), nobody, _ -> new FileProtection.Acl(stranger),
                OAuthTokenCache.LOCK_WAIT);
        assertThatThrownBy(() -> lockExpectingFailure(foreignOwner)).isInstanceOf(IOException.class)
                .hasMessageContaining("owned by another account");
    }
}
