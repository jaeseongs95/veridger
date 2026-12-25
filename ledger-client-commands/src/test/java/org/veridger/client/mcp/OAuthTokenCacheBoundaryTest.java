// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ProcessUser;
import org.veridger.commandline.testing.SwappedFile;
import org.veridger.files.AclAccess;
import org.veridger.files.FileKind;
import org.veridger.files.FileProtection;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.WellKnownAccount;
import org.veridger.files.WellKnownAccounts;
import org.veridger.commandline.SystemProcessUser;
import org.veridger.testing.DirectoryLinks;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Boundary, corruption, race and protection-failure cases for {@link OAuthTokenCache}. */
@VeridgerKind("UNIT")
class OAuthTokenCacheBoundaryTest {

    private static final String RESOURCE = "https://mcp.example/mcp";
    private static final String ISSUER = "https://issuer.example";

    @TempDir
    Path root;

    private Path home;
    private Path directory;
    private final ProcessUser ownerOfHome = _ -> Files.getOwner(home);

    @BeforeEach
    void prepareHome() throws IOException {
        home = Files.createDirectory(root.resolve("home"));
        directory = home.resolve(".veridger").resolve("oauth");
    }

    private OAuthTokenCache plainCache() {
        return cache(JsonMapper.builder().build(), _ -> new FileProtection.Unprotected());
    }

    private OAuthTokenCache cache(JsonMapper mapper, UnaryOperator<FileProtection> protectionOf) {
        return new OAuthTokenCache(mapper, ownerOfHome, directory, WellKnownAccounts.host(), protectionOf);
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

    private static JacksonException sampleJacksonException() {
        try {
            JsonMapper.builder().build().readValue("{", Object.class);
        } catch (JacksonException expected) {
            return expected;
        }
        throw new AssertionError("expected malformed JSON to throw JacksonException");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6364")
    @Test
    @DisplayName("default constructor resolves the veridger oauth folder beneath user home")
    void defaultConstructorResolvesVeridgerOauthFolder() {
        OAuthTokenCache cache = new OAuthTokenCache(JsonMapper.builder().build(), new SystemProcessUser());
        Path expected = Path.of(System.getProperty("user.home")).resolve(".veridger").resolve("oauth")
                .toAbsolutePath().normalize();

        assertThat(cache.directory()).isEqualTo(expected);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7529")
    @Test
    @DisplayName("a cache folder whose path steps back over a link is refused before anything is created")
    void aStepBackOverALinkIsRefused() throws IOException {
        Path link = root.resolve("link");
        DirectoryLinks.createDirectoryLink(link, Files.createDirectory(home.resolve("deep")));
        OAuthTokenCache cache = new OAuthTokenCache(JsonMapper.builder().build(), ownerOfHome,
                link.resolve("..").resolve(".veridger").resolve("oauth"), WellKnownAccounts.host(),
                _ -> new FileProtection.Unprotected());

        assertThatThrownBy(() -> lockExpectingFailure(cache)).isInstanceOf(IOException.class)
                .hasMessageContaining("symbolic link or reparse point");
        assertThat(root.resolve(".veridger")).doesNotExist();
        assertThat(home.resolve(".veridger")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6365")
    @Test
    @DisplayName("locking on a file system without posix or acl protection fails explicitly")
    void lockRefusesUnsupportedFileSystem() throws IOException {
        try (FileSystem zip = FileSystems.newFileSystem(root.resolve("cache.zip"), Map.of("create", "true"))) {
            OAuthTokenCache cache = new OAuthTokenCache(JsonMapper.builder().build(), new SystemProcessUser(),
                    zip.getPath("/home/.veridger/oauth"));

            assertThatThrownBy(() -> lockExpectingFailure(cache))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("protection is unavailable");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6366")
    @Test
    @DisplayName("read ignores records with mismatched resource fields or blank required fields and accepts exact limit size")
    void readRejectsMismatchedResourcesAndAcceptsExactSizeLimit() throws IOException {
        OAuthTokenCache cache = plainCache();

        try (OAuthTokenCache.Locked locked = cache.lock(RESOURCE, RESOURCE, ISSUER)) {
            locked.write(entry("client-1", "access-1"));
            Path token = files("token-").getFirst();
            String good = Files.readString(token);

            Files.writeString(token, good.replace("\"requested_resource\":\"" + RESOURCE + "\"",
                    "\"requested_resource\":\"https://other.example/mcp\""));
            assertThat(locked.read()).as("mismatched requested_resource").isEmpty();

            Files.writeString(token, good.replace("\"resource\":\"" + RESOURCE + "\"",
                    "\"resource\":\"https://other.example/mcp\""));
            assertThat(locked.read()).as("mismatched resource").isEmpty();

            Files.writeString(token, good.replace("\"redirect_uri\":\"http://127.0.0.1:1/callback\"",
                    "\"redirect_uri\":\"   \""));
            assertThat(locked.read()).as("blank redirect_uri").isEmpty();

            Files.writeString(token, good.replace("\"token_endpoint\":\"https://issuer.example/token\"",
                    "\"token_endpoint\":\"   \""));
            assertThat(locked.read()).as("blank token_endpoint").isEmpty();

            Files.writeString(token, good.replace("\"access_token\":\"access-1\"", "\"access_token\":null"));
            assertThat(locked.read()).as("null access_token").isEmpty();

            String exactLimit = good + " ".repeat(64 * 1024 - good.length());
            Files.writeString(token, exactLimit);
            assertThat(locked.read()).as("record at exact 64 KiB limit")
                    .hasValueSatisfying(read -> assertThat(read.accessToken()).isEqualTo("access-1"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7530")
    @Test
    @DisplayName("write rejects blank redirect uri, empty token endpoint, and blank access token")
    void writeRejectsBlankAndEmptyEndpointOrTokenFields() throws IOException {
        OAuthTokenCache cache = plainCache();
        List<OAuthTokenCache.Entry> invalid = List.of(
                new OAuthTokenCache.Entry(RESOURCE, RESOURCE, ISSUER, "c", "   ", "t", "a", "x", 1L),
                new OAuthTokenCache.Entry(RESOURCE, RESOURCE, ISSUER, "c", "r", "", "a", "x", 1L),
                new OAuthTokenCache.Entry(RESOURCE, RESOURCE, ISSUER, "c", "r", "t", "   ", "x", 1L));

        try (OAuthTokenCache.Locked locked = cache.lock(RESOURCE, RESOURCE, ISSUER)) {
            for (OAuthTokenCache.Entry bad : invalid) {
                assertThatThrownBy(() -> locked.write(bad))
                        .isInstanceOf(IOException.class)
                        .hasMessageContaining("does not match");
            }
            assertThat(files("token-")).isEmpty();
            assertThat(files("index-")).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6367")
    @Test
    @DisplayName("write succeeds when previous index is corrupt, blank, or points to an already deleted token file")
    void writeHandlesCorruptBlankOrOrphanedPreviousIndex() throws IOException {
        OAuthTokenCache cache = plainCache();

        try (OAuthTokenCache.Locked locked = cache.lock(RESOURCE, RESOURCE, ISSUER)) {
            locked.write(entry("client-1", "access-1"));
            Path index = files("index-").getFirst();

            Files.writeString(index, "not-json");
            locked.write(entry("client-2", "access-2"));
            assertThat(locked.read()).hasValueSatisfying(read -> assertThat(read.clientId()).isEqualTo("client-2"));

            Files.writeString(index, "{\"client_id\":\"   \"}");
            locked.write(entry("client-3", "access-3"));
            assertThat(locked.read()).hasValueSatisfying(read -> assertThat(read.clientId()).isEqualTo("client-3"));

            for (Path tokenFile : files("token-")) {
                Files.delete(tokenFile);
            }
            locked.write(entry("client-4", "access-4"));
            assertThat(locked.read()).hasValueSatisfying(read -> assertThat(read.clientId()).isEqualTo("client-4"));
            assertThat(files("token-")).hasSize(1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6368")
    @Test
    @DisplayName("write wraps serialization failures for both entry and index records")
    void writeWrapsSerializationFailuresForEntryAndIndex() throws IOException {
        JacksonException serializationError = sampleJacksonException();

        JsonMapper entryFailing = mock(JsonMapper.class);
        when(entryFailing.writeValueAsBytes(any())).thenThrow(serializationError);
        OAuthTokenCache failOnEntry = cache(entryFailing, _ -> new FileProtection.Unprotected());

        try (OAuthTokenCache.Locked locked = failOnEntry.lock(RESOURCE, RESOURCE, ISSUER)) {
            assertThatThrownBy(() -> locked.write(entry("client-1", "access-1")))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("record could not be serialized")
                    .hasCause(serializationError);
            assertThat(files("token-")).isEmpty();
            assertThat(files("index-")).isEmpty();
        }

        JsonMapper real = JsonMapper.builder().build();
        AtomicInteger calls = new AtomicInteger();
        JsonMapper indexFailing = mock(JsonMapper.class);
        when(indexFailing.writeValueAsBytes(any())).thenAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                return real.writeValueAsBytes(invocation.getArgument(0));
            }
            throw serializationError;
        });
        OAuthTokenCache failOnIndex = cache(indexFailing, _ -> new FileProtection.Unprotected());

        try (OAuthTokenCache.Locked locked = failOnIndex.lock(RESOURCE, RESOURCE, ISSUER)) {
            assertThatThrownBy(() -> locked.write(entry("client-1", "access-1")))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("index could not be serialized")
                    .hasCause(serializationError);
            assertThat(files("index-")).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6369")
    @Test
    @DisplayName("invalidate removes a corrupt index and an index whose token file is already missing")
    void invalidateHandlesCorruptIndexAndMissingTokenFile() throws IOException {
        OAuthTokenCache cache = plainCache();

        try (OAuthTokenCache.Locked locked = cache.lock(RESOURCE, RESOURCE, ISSUER)) {
            locked.write(entry("client-1", "access-1"));
            Path index = files("index-").getFirst();
            Files.writeString(index, "malformed");

            locked.invalidate();
            assertThat(files("index-")).isEmpty();
            assertThat(files("token-")).hasSize(1);

            Files.delete(files("token-").getFirst());
            locked.write(entry("client-2", "access-2"));
            Files.delete(files("token-").getFirst());

            locked.invalidate();
            assertThat(files("index-")).isEmpty();
            assertThat(files("token-")).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6370")
    @Test
    @DisplayName("lock file handles concurrent creation race, settlement failure, and exposure before opening channel")
    void lockFileRaceSettlementFailureAndExposureAreHandled() throws IOException {
        FileProtection plain = new FileProtection.Unprotected();
        FileProtection.Exposure exposure = new FileProtection.Exposure.PosixMode("rw-r-----");

        UnaryOperator<FileProtection> racingLock = _ -> mock(FileProtection.Unprotected.class, invocation -> {
            if ("fileAttributes".equals(invocation.getMethod().getName())) {
                try (Stream<Path> existing = Files.list(directory)) {
                    boolean hasLock = existing.anyMatch(path -> path.getFileName().toString().startsWith("lock-"));
                    if (!hasLock) {
                        Path lockPath = directory.resolve("lock-" + lockKeyHash() + ".lck");
                        Files.createFile(lockPath);
                    }
                }
            }
            return invocation.getMethod().invoke(plain, invocation.getArguments());
        });
        try (OAuthTokenCache.Locked locked = cache(JsonMapper.builder().build(), racingLock)
                .lock(RESOURCE, RESOURCE, ISSUER)) {
            assertThat(locked).isNotNull();
        }

        for (Path file : files("lock-")) {
            Files.delete(file);
        }

        OAuthTokenCache unsettledCache = cache(JsonMapper.builder().build(),
                exposing(plain, "settle", path -> path.getFileName().toString().startsWith("lock-"), exposure));
        assertThatThrownBy(() -> lockExpectingFailure(unsettledCache))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("lock is not private");
        assertThat(files("lock-")).as("the exposed lock file is not left for the next sign-in").isEmpty();

        AtomicInteger lockChecks = new AtomicInteger();
        OAuthTokenCache exposedCache = cache(JsonMapper.builder().build(), exposing(plain, "openExposure",
                path -> path.getFileName().toString().startsWith("lock-") && lockChecks.incrementAndGet() == 2, exposure));
        assertThatThrownBy(() -> lockExpectingFailure(exposedCache))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("outside the current account");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6371")
    @Test
    @DisplayName("atomic write deletes unsettled temp file, rejects directory target, and verifies post-move privacy")
    void writeAtomicCleansUpTempFileAndValidatesTarget() throws IOException {
        FileProtection plain = new FileProtection.Unprotected();
        FileProtection.Exposure exposure = new FileProtection.Exposure.PosixMode("rw-r-----");

        UnaryOperator<FileProtection> unsettledTemp = exposing(plain, "settle",
                path -> path.getFileName().toString().startsWith("..pinned-"), exposure);
        try (OAuthTokenCache.Locked locked = cache(JsonMapper.builder().build(), unsettledTemp)
                .lock(RESOURCE, RESOURCE, ISSUER)) {
            assertThatThrownBy(() -> locked.write(entry("client-1", "access-1")))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("file is not private");
            assertThat(files("..pinned-")).isEmpty();
            assertThat(files("token-")).isEmpty();
        }

        try (OAuthTokenCache.Locked locked = plainCache().lock(RESOURCE, RESOURCE, ISSUER)) {
            locked.write(entry("client-1", "access-1"));
            Path token = files("token-").getFirst();
            Files.delete(token);
            Files.createDirectory(token);

            assertThatThrownBy(() -> locked.write(entry("client-1", "access-2")))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("not a private regular file");
            assertThat(files("..pinned-")).isEmpty();
            Files.delete(token);
        }

        AtomicBoolean failAfterMove = new AtomicBoolean(false);
        UnaryOperator<FileProtection> exposedAfterMove = exposing(plain, "openExposure",
                path -> failAfterMove.get() && path.getFileName().toString().startsWith("token-"), exposure);
        try (OAuthTokenCache.Locked locked = cache(JsonMapper.builder().build(), exposedAfterMove)
                .lock(RESOURCE, RESOURCE, ISSUER)) {
            failAfterMove.set(true);
            assertThatThrownBy(() -> locked.write(entry("client-9", "access-9")))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("outside the current account");
            assertThat(files("token-")).hasSize(1);
            assertThat(files("..pinned-")).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7531")
    @Test
    @DisplayName("another file that takes the path of a new record before it gets the name is never read as a token")
    void aSwappedRecordIsNeverStored() {
        SwappedFile.assertNeverInstalled(home, folder -> {
            OAuthTokenCache cache = new OAuthTokenCache(JsonMapper.builder().build(), ownerOfHome,
                    folder.resolve(".veridger").resolve("oauth"), WellKnownAccounts.host(), _ -> new FileProtection.Unprotected());
            try (OAuthTokenCache.Locked locked = cache.lock(RESOURCE, RESOURCE, ISSUER)) {
                locked.write(entry("client-1", "access-1"));
                assertThat(locked.read()).hasValueSatisfying(read -> assertThat(read.accessToken()).isEqualTo("access-1"));
            }
        }, () -> assertThat(directory).isDirectoryContaining(file -> file.getFileName().toString().startsWith("token-")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6372")
    @Test
    @DisplayName("acl cache refuses unsettled parent directory, controlling ancestor acl, and foreign cache owner")
    void aclAncestorsAndForeignCacheOwnerAreRefused() throws IOException {
        assumeTrue(FileKind.of(root) == FileKind.ACL, "needs a file system with ACLs");
        UserPrincipal actualOwner = Files.getOwner(home);
        AclAccess.set(home, ServicePrincipalAcl.ownerOnly(actualOwner, true));

        OAuthTokenCache unsettledParentCache = cache(JsonMapper.builder().build(),
                exposing(new FileProtection.Acl(actualOwner), "settle",
                        path -> ".veridger".equals(path.getFileName().toString()),
                        new FileProtection.Exposure.AclPrincipal("PC\\other")));
        assertThatThrownBy(() -> lockExpectingFailure(unsettledParentCache))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("directory is not private");

        Path foreignHome = Files.createDirectory(root.resolve("foreign-cache-home"));
        Path foreignParent = Files.createDirectory(foreignHome.resolve(".veridger"));
        Path foreignOauth = Files.createDirectory(foreignParent.resolve("oauth"));
        AclAccess.set(foreignHome, ServicePrincipalAcl.ownerOnly(actualOwner, true));
        AclAccess.set(foreignParent, ServicePrincipalAcl.ownerOnly(actualOwner, true));
        AclAccess.set(foreignOauth, ServicePrincipalAcl.ownerOnly(actualOwner, true));

        UserPrincipal stranger = () -> "PC\\stranger";
        WellKnownAccounts trustActualAsSystem = account -> account == WellKnownAccount.SYSTEM
                ? actualOwner.getName()
                : "NOBODY\\" + account.name();
        OAuthTokenCache foreignCacheOwner = new OAuthTokenCache(JsonMapper.builder().build(),
                _ -> stranger, foreignOauth, trustActualAsSystem,
                _ -> new FileProtection.Acl(stranger));
        assertThatThrownBy(() -> lockExpectingFailure(foreignCacheOwner))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("not a private directory");

        Path writableHome = Files.createDirectory(root.resolve("writable-home"));
        UserPrincipal service = ServicePrincipalAcl.principal(root.getFileSystem());
        List<AclEntry> writableAcl = new ArrayList<>(ServicePrincipalAcl.ownerOnly(actualOwner, true));
        writableAcl.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(service)
                .setPermissions(EnumSet.of(AclEntryPermission.WRITE_DATA)).build());
        AclAccess.set(writableHome, writableAcl);

        OAuthTokenCache writableHomeCache = new OAuthTokenCache(JsonMapper.builder().build(), ownerOfHome,
                writableHome.resolve(".veridger").resolve("oauth"), WellKnownAccounts.host(),
                _ -> new FileProtection.Acl(actualOwner));
        assertThatThrownBy(() -> lockExpectingFailure(writableHomeCache))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("lets another account change it");
    }

    /**
     * A protection that answers as {@code real} does, except that its {@code check} finds {@code exposure} on every path that
     * {@code where} accepts.
     */
    private static UnaryOperator<FileProtection> exposing(FileProtection real, String check, Predicate<Path> where,
            FileProtection.Exposure exposure) {
        return _ -> mock(real.getClass(), invocation -> {
            if (check.equals(invocation.getMethod().getName()) && where.test(invocation.getArgument(0))) {
                return Optional.of(exposure);
            }
            return invocation.getMethod().invoke(real, invocation.getArguments());
        });
    }

    /** Locks where the cache must refuse; a lock that it gives after all is released again. */
    private static void lockExpectingFailure(OAuthTokenCache cache) throws IOException {
        try (var _ = cache.lock(RESOURCE, RESOURCE, ISSUER)) {
            throw new AssertionError("the cache was locked instead of refused");
        }
    }

    private static String lockKeyHash() {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest((RESOURCE + "\0" + RESOURCE + "\0" + ISSUER).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
