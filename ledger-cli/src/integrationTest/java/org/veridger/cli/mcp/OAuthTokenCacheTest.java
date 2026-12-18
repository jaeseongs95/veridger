// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.mcp;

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
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.cli.secret.ProcessUser;
import org.veridger.files.FileKind;
import org.veridger.files.FileLocks;
import org.veridger.files.FileProtection;
import org.veridger.files.AclAccess;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.WellKnownAccounts;
import tools.jackson.databind.json.JsonMapper;

/**
 * The credential cache itself, folder by folder and file by file: what it makes, what it keeps and what it refuses. The account of
 * the process is the owner of the temporary home that the test makes, so the checks of the owner do not depend on whether the test
 * runs elevated; {@link FileProtection.Unprotected} makes the folders and files with no ACL of their own, so that the branch for a
 * file system with POSIX permissions (home owned by the account, {@code ~/.veridger} private) runs on every host.
 */
class OAuthTokenCacheTest {

    private static final String RESOURCE = "https://mcp.example/mcp";
    private static final String ISSUER = "https://issuer.example";

    @TempDir
    Path root;

    private Path home;
    private Path directory;
    private final ProcessUser ownerOfHome = fileSystem -> Files.getOwner(home);

    @BeforeEach
    void makeTheHome() throws IOException {
        home = Files.createDirectory(root.resolve("home"));
        directory = home.resolve(".veridger").resolve("oauth");
    }

    private OAuthTokenCache cache(UnaryOperator<FileProtection> protectionOf) {
        return new OAuthTokenCache(JsonMapper.builder().build(), ownerOfHome, directory, WellKnownAccounts.host(),
                protectionOf);
    }

    /** A cache of a file system with POSIX permissions, as far as the cache can tell: no entries of its own, the owner judged. */
    private OAuthTokenCache plainCache() {
        return cache(protection -> new FileProtection.Unprotected());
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

    @Test
    @DisplayName("a record that does not match the identity it is written for, or lacks what a sign-in needs, is refused and nothing is written")
    void writeRefusesAMismatchedOrIncompleteRecord() throws IOException {
        OAuthTokenCache cache = plainCache();
        String other = "https://other.example/mcp";
        List<OAuthTokenCache.Entry> refused = List.of(
                new OAuthTokenCache.Entry(other, RESOURCE, ISSUER, "c", "r", "t", "a", "x", 1L),
                new OAuthTokenCache.Entry(RESOURCE, other, ISSUER, "c", "r", "t", "a", "x", 1L),
                new OAuthTokenCache.Entry(RESOURCE, RESOURCE, other, "c", "r", "t", "a", "x", 1L),
                new OAuthTokenCache.Entry(RESOURCE, RESOURCE, ISSUER, null, "r", "t", "a", "x", 1L),
                new OAuthTokenCache.Entry(RESOURCE, RESOURCE, ISSUER, " ", "r", "t", "a", "x", 1L),
                new OAuthTokenCache.Entry(RESOURCE, RESOURCE, ISSUER, "c", null, "t", "a", "x", 1L),
                new OAuthTokenCache.Entry(RESOURCE, RESOURCE, ISSUER, "c", "r", " ", "a", "x", 1L),
                new OAuthTokenCache.Entry(RESOURCE, RESOURCE, ISSUER, "c", "r", "t", null, "x", 1L));

        try (OAuthTokenCache.Locked locked = cache.lock(RESOURCE, RESOURCE, ISSUER)) {
            for (OAuthTokenCache.Entry entry : refused) {
                assertThatThrownBy(() -> locked.write(entry)).isInstanceOf(IOException.class)
                        .hasMessageContaining("does not match");
            }
            assertThat(files("token-")).isEmpty();
            assertThat(files("index-")).isEmpty();
        }
    }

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
            Files.writeString(index, "{\"client_id\":\"client-other\"}");
            assertThat(locked.read()).as("an index that names a record that is not there").isEmpty();
            Files.writeString(index, "null");
            assertThat(locked.read()).as("an index that is null").isEmpty();

            Files.writeString(index, goodIndex);
            assertThat(locked.read()).isPresent();
            Files.writeString(token, "not json");
            assertThat(locked.read()).as("a damaged record").isEmpty();
            Files.writeString(token, good.replace("\"issuer\":\"" + ISSUER + "\"", "\"issuer\":\"https://x.example\""));
            assertThat(locked.read()).as("a record of another issuer").isEmpty();
            Files.writeString(token, good.replace("\"client_id\":\"client-1\"", "\"client_id\":\"client-9\""));
            assertThat(locked.read()).as("a record of another registration").isEmpty();
            Files.writeString(token, good.replace("\"access_token\":\"access-1\"", "\"access_token\":\" \""));
            assertThat(locked.read()).as("a record without an access token").isEmpty();
            Files.writeString(token, good.replace("\"token_endpoint\":\"https://issuer.example/token\"", "\"token_endpoint\":null"));
            assertThat(locked.read()).as("a record without a token endpoint").isEmpty();
            Files.writeString(token, good.replace("\"redirect_uri\":\"http://127.0.0.1:1/callback\"", "\"redirect_uri\":null"));
            assertThat(locked.read()).as("a record without a redirect address").isEmpty();
            Files.writeString(token, "null");
            assertThat(locked.read()).as("a record that is null").isEmpty();

            Files.writeString(token, good);
            assertThat(locked.read()).as("and the good record is read again").isPresent();
        }
    }

    @Test
    @DisplayName("a record larger than the limit is refused rather than read")
    void anOversizedRecordIsRefused() throws IOException {
        OAuthTokenCache cache = plainCache();

        try (OAuthTokenCache.Locked locked = cache.lock(RESOURCE, RESOURCE, ISSUER)) {
            locked.write(entry("client-1", "access-1"));
            Files.writeString(files("index-").getFirst(), "x".repeat(64 * 1024 + 1));

            assertThatThrownBy(locked::read).isInstanceOf(IOException.class).hasMessageContaining("size is invalid");
        }
    }

    @Test
    @DisplayName("the lock is held by one holder at a time, whoever asks for it in the process, and close can be called again")
    void theLockIsExclusive() throws Exception {
        OAuthTokenCache cache = plainCache();
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<OAuthTokenCache.Locked> second;
            OAuthTokenCache.Locked first = cache.lock(RESOURCE, RESOURCE, ISSUER);
            try {
                second = pool.submit(() -> cache.lock(RESOURCE, RESOURCE, ISSUER));

                assertThatThrownBy(() -> second.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);

                // released here; the close in the finally block finds it released and does nothing
                first.close();
            } finally {
                first.close();
            }
            try (OAuthTokenCache.Locked acquired = second.get(10, TimeUnit.SECONDS)) {
                assertThat(acquired).isNotNull();
            }
        }
        try (OAuthTokenCache.Locked again = cache.lock(RESOURCE, RESOURCE, ISSUER)) {
            assertThat(again).as("the lock is free again once it was released").isNotNull();
        }
    }

    @Test
    @DisplayName("a sign-in waits for the lock only so long: past its limit the lock is refused as busy, naming the lock file, and the holder keeps it")
    void theWaitForTheLockHasALimit() throws Exception {
        OAuthTokenCache hurried = new OAuthTokenCache(JsonMapper.builder().build(), ownerOfHome, directory, WellKnownAccounts.host(),
                protection -> new FileProtection.Unprotected(), Duration.ofMillis(300));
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

    @Test
    @DisplayName("a thread that is interrupted while it waits for the lock stops waiting, keeps its interrupt and reports an IOException")
    void waitingForTheLockCanBeInterrupted() throws Exception {
        OAuthTokenCache cache = plainCache();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<Boolean> interrupted = new AtomicReference<>();
        try (OAuthTokenCache.Locked held = cache.lock(RESOURCE, RESOURCE, ISSUER)) {
            Thread waiting = new Thread(() -> {
                try {
                    cache.lock(RESOURCE, RESOURCE, ISSUER).close();
                } catch (IOException | RuntimeException e) {
                    failure.set(e);
                    interrupted.set(Thread.currentThread().isInterrupted());
                }
            });
            waiting.start();
            waiting.join(300);
            assertThat(waiting.isAlive()).isTrue();

            waiting.interrupt();
            waiting.join(10_000);

            assertThat(waiting.isAlive()).isFalse();
            assertThat(held).isNotNull();
        }
        assertThat(failure.get()).isInstanceOf(IOException.class).hasMessageContaining("interrupted while waiting for the lock");
        assertThat(interrupted.get()).isTrue();
    }

    @Test
    @DisplayName("the home must be a directory the account owns where the file system has POSIX permissions; one that another account owns or that is not a directory is refused and nothing is made")
    void aHomeThatIsNotTheAccountsIsRefused() throws IOException {
        UserPrincipal stranger = () -> "stranger";
        OAuthTokenCache another = new OAuthTokenCache(JsonMapper.builder().build(), fileSystem -> stranger, directory,
                WellKnownAccounts.host(), protection -> new FileProtection.Unprotected());
        assertThatThrownBy(() -> another.lock(RESOURCE, RESOURCE, ISSUER)).isInstanceOf(IOException.class)
                .hasMessageContaining("home directory is unsafe");
        assertThat(home.resolve(".veridger")).doesNotExist();

        Path fileHome = Files.createFile(root.resolve("file-home"));
        OAuthTokenCache notADirectory = new OAuthTokenCache(JsonMapper.builder().build(), ownerOfHome,
                fileHome.resolve(".veridger").resolve("oauth"), WellKnownAccounts.host(),
                protection -> new FileProtection.Unprotected());
        assertThatThrownBy(() -> notADirectory.lock(RESOURCE, RESOURCE, ISSUER)).isInstanceOf(IOException.class)
                .hasMessageContaining("home directory is unsafe");
    }

    @Test
    @DisplayName("a folder at the top of the file system has no home, so there is no cache, on either kind of file system")
    void aFolderWithoutAHomeIsRefused() throws IOException {
        Path top = root.getRoot();
        UserPrincipal owner = Files.getOwner(home);
        OAuthTokenCache plain = new OAuthTokenCache(JsonMapper.builder().build(), ownerOfHome, top, WellKnownAccounts.host(),
                protection -> new FileProtection.Unprotected());
        OAuthTokenCache acl = new OAuthTokenCache(JsonMapper.builder().build(), ownerOfHome, top.resolve("oauth"),
                WellKnownAccounts.host(), protection -> new FileProtection.Acl(owner));

        assertThatThrownBy(() -> plain.lock(RESOURCE, RESOURCE, ISSUER)).isInstanceOf(IOException.class)
                .hasMessageContaining("home directory is unavailable");
        assertThatThrownBy(() -> acl.lock(RESOURCE, RESOURCE, ISSUER)).isInstanceOf(IOException.class)
                .hasMessageContaining("home directory is unavailable");
    }

    @Test
    @DisplayName("a cache folder or a lock that is not what the cache makes (a file for a folder, a folder for the lock file) is refused")
    void somethingElseInPlaceOfTheCacheIsRefused() throws IOException {
        Files.createDirectories(directory.getParent());
        Files.writeString(directory, "a file where the folder should be");
        OAuthTokenCache fileForFolder = plainCache();
        assertThatThrownBy(() -> fileForFolder.lock(RESOURCE, RESOURCE, ISSUER)).isInstanceOf(IOException.class)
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

        assertThatThrownBy(() -> cache.lock(RESOURCE, RESOURCE, ISSUER)).isInstanceOf(IOException.class)
                .hasMessageContaining("not a private regular file");
    }

    /** A protection of the kind that has no entries of its own, whose answers are the ones that {@code answer} gives, else the plain ones. */
    private static UnaryOperator<FileProtection> answering(String method, Object answer) {
        FileProtection plain = new FileProtection.Unprotected();
        return protection -> mock(FileProtection.Unprotected.class, invocation ->
                method.equals(invocation.getMethod().getName()) ? answer
                        : invocation.getMethod().invoke(plain, invocation.getArguments()));
    }

    @Test
    @DisplayName("a path of the cache that another account can reach is refused, and so is one that cannot be settled as private")
    void anExposedPathIsRefused() {
        FileProtection.Exposure exposure = new FileProtection.Exposure.PosixMode("rw-r-----");

        OAuthTokenCache cannotSettle = cache(answering("settle", Optional.of(exposure)));
        OAuthTokenCache exposed = cache(answering("openExposure", Optional.of(exposure)));

        assertThatThrownBy(() -> cannotSettle.lock(RESOURCE, RESOURCE, ISSUER))
                .isInstanceOf(IOException.class).hasMessageContaining("not private");
        assertThat(home.resolve(".veridger")).as("what was made is left for the next run to judge").isDirectory();

        assertThatThrownBy(() -> exposed.lock(RESOURCE, RESOURCE, ISSUER))
                .isInstanceOf(IOException.class).hasMessageContaining("outside the current account");
    }

    @Test
    @DisplayName("a folder that another process made between the check and the creation is used when it is the folder the cache needs, and judged like any other")
    void aRaceForTheFolderIsAccepted() throws IOException {
        FileProtection plain = new FileProtection.Unprotected();
        UnaryOperator<FileProtection> racing = protection -> mock(FileProtection.Unprotected.class, invocation -> {
            if ("directoryAttributes".equals(invocation.getMethod().getName())) {
                // the other process creates the folder after this one has found it missing and before it creates it
                for (Path folder : List.of(directory.getParent(), directory)) {
                    if (!Files.exists(folder)) {
                        Files.createDirectory(folder);
                        break;
                    }
                }
            }
            return invocation.getMethod().invoke(plain, invocation.getArguments());
        });

        try (OAuthTokenCache.Locked locked = cache(racing).lock(RESOURCE, RESOURCE, ISSUER)) {
            assertThat(locked).isNotNull();
        }
        assertThat(directory).isDirectory();
    }

    @Test
    @DisplayName("on a file system with ACLs a folder that another process made between the check and the creation is used when it is safe")
    void aRaceForTheFolderIsAcceptedWithAcls() throws IOException {
        assumeTrue(FileKind.of(root.getFileSystem()) == FileKind.ACL, "needs a file system with ACLs");
        UserPrincipal owner = Files.getOwner(home);
        AclAccess.set(home, ServicePrincipalAcl.ownerOnly(owner, true));
        FileProtection.Acl real = new FileProtection.Acl(owner);
        UnaryOperator<FileProtection> racing = protection -> mock(FileProtection.Acl.class, invocation -> {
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

        try (OAuthTokenCache.Locked locked = cache(racing).lock(RESOURCE, RESOURCE, ISSUER)) {
            locked.write(entry("client-1", "access-1"));
            assertThat(locked.read()).isPresent();
        }
        assertThat(directory).isDirectory();
    }

    @Test
    @DisplayName("on a file system with ACLs a folder above the cache that is not a directory, or that an account other than the account, the system and the administrators owns, is refused")
    void aclAncestorsAreJudged() throws IOException {
        assumeTrue(FileKind.of(root.getFileSystem()) == FileKind.ACL, "needs a file system with ACLs");
        UserPrincipal owner = Files.getOwner(home);
        // a home as Windows makes one: only the account, the system and the administrators (what this test checks is not the ACL)
        AclAccess.set(home, ServicePrincipalAcl.ownerOnly(owner, true));
        UnaryOperator<FileProtection> acl = protection -> new FileProtection.Acl(owner);

        Files.createFile(home.resolve(".veridger"));
        OAuthTokenCache parentIsAFile = cache(acl);
        assertThatThrownBy(() -> parentIsAFile.lock(RESOURCE, RESOURCE, ISSUER)).isInstanceOf(IOException.class)
                .hasMessageContaining("link or not a directory");

        Path fileAsHome = Files.createFile(root.resolve("file-home"));
        OAuthTokenCache homeIsAFile = new OAuthTokenCache(JsonMapper.builder().build(), ownerOfHome,
                fileAsHome.resolve(".veridger").resolve("oauth"), WellKnownAccounts.host(), acl);
        assertThatThrownBy(() -> homeIsAFile.lock(RESOURCE, RESOURCE, ISSUER)).isInstanceOf(IOException.class)
                .hasMessageContaining("link or not a directory");

        UserPrincipal stranger = () -> "NOBODY\\stranger";
        WellKnownAccounts nobody = account -> "NOBODY\\" + account.name();
        Path otherHome = Files.createDirectories(root.resolve("other-home"));
        OAuthTokenCache foreignOwner = new OAuthTokenCache(JsonMapper.builder().build(), ignored -> stranger,
                otherHome.resolve(".veridger").resolve("oauth"), nobody, protection -> new FileProtection.Acl(stranger));
        assertThatThrownBy(() -> foreignOwner.lock(RESOURCE, RESOURCE, ISSUER)).isInstanceOf(IOException.class)
                .hasMessageContaining("owned by another account");
    }
}
