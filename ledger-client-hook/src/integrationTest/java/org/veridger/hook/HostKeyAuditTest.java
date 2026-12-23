// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalNotFoundException;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.AttestationException;
import org.veridger.attestation.AttestationToken;
import org.veridger.attestation.PublicKeys;
import org.veridger.hook.keys.HostKeyException;
import org.veridger.hook.keys.HostKeyStore;
import tools.jackson.databind.JsonNode;

/**
 * HK-032 to HK-036 and HK-038: what the hook signs for (the server of a call), the key of each server, the protection of the
 * key folder on a file system with ACLs (Windows) and the key folder setting. Capability tests, never an operating system
 * test: the ACL case runs where the default file system has the ACL attribute view.
 */
@VeridgerKind("INT")
@ExtendWith(HookExtension.class)
class HostKeyAuditTest {

    private static final String SERVER = "ledger";
    private static final JsonNode EMPTY = Json.of("{}");
    private static final String EVERYONE = "Everyone";

    /**
     * A principal other than the current user: the group Everyone (the lookup of a SID text is not supported by the JDK),
     * or the group Users.
     */
    private static UserPrincipal anotherPrincipal() throws IOException {
        for (String name : List.of(EVERYONE, "BUILTIN\\Users", "Users")) {
            Optional<UserPrincipal> found = principalNamed(name);
            if (found.isPresent()) {
                return found.get();
            }
        }
        throw new AssertionError("no group to widen the ACL with");
    }

    /** The principal of this name, or empty when the file system does not know it. */
    private static Optional<UserPrincipal> principalNamed(String name) throws IOException {
        try {
            return Optional.of(FileSystems.getDefault().getUserPrincipalLookupService().lookupPrincipalByName(name));
        } catch (UserPrincipalNotFoundException unknown) {
            return Optional.empty();
        }
    }

    private static boolean acl() {
        return FileSystems.getDefault().supportedFileAttributeViews().contains("acl");
    }

    // ---- HK-032 ----

    static Stream<Arguments> foreignPrefixNames() {
        HostScenario claude = new ClaudeHost();
        HostScenario agy = AntigravityHost.INSTANCE;
        return Stream.of(
                Arguments.argumentSet("claude prefix is not the server", claude, "mcp__a__b_ledger_issue_save"),
                Arguments.argumentSet("claude the former codex_apps namespace", claude, "mcp__codex_apps__app_ledger_ledger_issue_save"),
                Arguments.argumentSet("claude no server", claude, "mcp__ledger_issue_save"),
                Arguments.argumentSet("antigravity prefix is not the server", agy, "mcp:test:other_ledger_issue_save"),
                Arguments.argumentSet("antigravity no server", agy, "mcp:ledger_issue_save"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9358")
    @ParameterizedTest
    @MethodSource("foreignPrefixNames")
    @DisplayName("HK-032 a tool name whose prefix before ledger_<op> is not the server segment (or a gateway prefix), or that names no server, is not signed (a look-alike server gets no signature), and no key is created for it")
    void foreignPrefixIsNotSigned(HostScenario host, String name, HookFixture fixture) {
        Run run = fixture.runClean(host, host.event(name, EMPTY));
        assertThat(run.document()).isEqualTo(host.untouched());
        assertThat(fixture.keyDirectory()).doesNotExist();
    }

    // ---- HK-033 ----

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9359")
    @Test
    @DisplayName("HK-033 host-key takes a server only, and prints the server, the public key and the fingerprint")
    void hostKeyNamesTheServer(HookFixture fixture) {
        Run run = fixture.run(new String[] {"host-key", "ledger"}, new byte[0]);
        assertThat(run.err()).isEmpty();
        assertThat(run.exit()).isZero();
        assertThat(run.out()).startsWith("server: ledger\npublic-key: ").contains("\nfingerprint: ");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9360")
    @Test
    @DisplayName("HK-033 the key of the PC is kept per server: two servers, two key files and keys, and a signature made for one server never verifies under the key of the other")
    void keysAreKeptPerServer(HookFixture fixture) throws IOException {
        HostScenario claude = new ClaudeHost();
        JsonNode input = Json.of("{\"marker\":\"two servers\"}");
        String author = claude.author(HookFixture.HOST_ID);
        Run first = fixture.runClean(claude, claude.event("mcp__ledger__ledger_issue_save", input));
        Run second = fixture.runClean(claude, claude.event("mcp__ledger-test__ledger-test_ledger_issue_save", input));
        Attestations.Stamp onLedger = fixture.stampCarrier("ledger", author, "issue_save", input, claude.stampedPart(first));
        Attestations.Stamp onTest = fixture.stampCarrier("ledger-test", author, "issue_save", input, claude.stampedPart(second));

        PublicKey ledgerKey = Attestations.publicKey(fixture.keyDirectory(), "ledger");
        PublicKey testKey = Attestations.publicKey(fixture.keyDirectory(), "ledger-test");
        assertThat(PublicKeys.encode(ledgerKey)).isNotEqualTo(PublicKeys.encode(testKey));
        assertThat(onLedger.claims().keyId()).isEqualTo(PublicKeys.fingerprint(ledgerKey))
                .isNotEqualTo(onTest.claims().keyId());
        assertThatThrownBy(() -> AttestationToken.parse(onLedger.token()).verify(testKey))
                .isInstanceOf(AttestationException.class);
        assertThatThrownBy(() -> AttestationToken.parse(onTest.token()).verify(ledgerKey))
                .isInstanceOf(AttestationException.class);
        try (Stream<Path> files = Files.list(fixture.keyDirectory())) {
            assertThat(files.map(path -> path.getFileName().toString()).toList()).containsExactlyInAnyOrder(
                    Attestations.keyFileName("ledger"), Attestations.keyFileName("ledger-test"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9361")
    @Test
    @DisplayName("HK-034 a key file that holds another server's key (a copied file) is refused as SERVER_MISMATCH: nothing is signed and the file is not changed")
    void aCopiedKeyFileIsRefused(HookFixture fixture) throws IOException {
        HostScenario claude = new ClaudeHost();
        fixture.runClean(claude, claude.event("mcp__ledger__ledger_issue_save", EMPTY));
        Path copy = fixture.keyDirectory().resolve(Attestations.keyFileName("other"));
        Files.copy(fixture.keyDirectory().resolve(Attestations.keyFileName("ledger")), copy,
                java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
        byte[] before = Files.readAllBytes(copy);

        Run run = fixture.runClean(claude, claude.event("mcp__other__ledger_issue_save", EMPTY));
        assertThat(run.document()).isEqualTo(claude.denied(Refusal.HOST_KEY_UNAVAILABLE));
        assertThat(Files.readAllBytes(copy)).isEqualTo(before);
        assertThatThrownBy(() -> TestStores.load(TestStores.open(fixture.keyDirectory()), "other"))
                .isInstanceOfSatisfying(HostKeyException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(HostKeyException.Reason.SERVER_MISMATCH));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9362")
    @ParameterizedTest
    @ValueSource(strings = {"{\"n\":9007199254740991,\"m\":-9007199254740991}",
            "{\"d\":0.10,\"e\":1e2,\"z\":-0,\"big\":1E+30}", "{\"a\":[1,2.50,{\"b\":null}],\"s\":\"한글\",\"t\":\"a\\u0000\\n\"}"})
    @DisplayName("HK-038 the token signs the digest of the arguments the hook returns (numbers, null, nesting, escapes), recomputed with the shared class")
    void theDigestCoversTheArgumentsAsReturned(String json, HookFixture fixture) {
        HostScenario claude = new ClaudeHost();
        JsonNode input = Json.of(json);
        Run run = fixture.runClean(claude, claude.event(claude.toolName("issue_save"), input));
        Attestations.Stamp stamp = fixture.stamp(claude, "issue_save", input, run);
        assertThat(stamp.token()).isNotBlank();
        assertThat(stamp.claims().tool()).isEqualTo(Hosts.canonical("issue_save"));
        assertThat(stamp.claims().argumentsDigest()).isNotBlank();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9363")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-038 a number that has no double (1e999) cannot be signed: denied ARGUMENTS_NOT_SIGNABLE, no key is created")
    void aNumberBeyondTheRangeOfADoubleIsDenied(HostScenario host, HookFixture fixture) {
        Run run = fixture.runClean(host, host.event(host.toolName("issue_save"), Json.raw("{\"n\":1e999}")));
        assertThat(run.document()).isEqualTo(host.denied(Refusal.ARGUMENTS_NOT_SIGNABLE));
        assertThat(fixture.keyDirectory()).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9364")
    @Test
    @DisplayName("HK-038 (audit2 N2) an integer beyond 2**53-1 (12345678901234567890) cannot be signed either: denied ARGUMENTS_NOT_SIGNABLE, no key is created")
    void anIntegerBeyondTheExactRangeIsDenied(HookFixture fixture) {
        HostScenario claude = new ClaudeHost();
        Run run = fixture.runClean(claude, claude.event(claude.toolName("issue_save"), Json.of("{\"n\":12345678901234567890}")));
        assertThat(run.document()).isEqualTo(claude.denied(Refusal.ARGUMENTS_NOT_SIGNABLE));
        assertThat(fixture.keyDirectory()).doesNotExist();
    }

    // ---- HK-035 ----

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9365")
    @Test
    @DisplayName("HK-035 ACL view: the key folder and the key file the hook creates grant their owner alone")
    void createdWithOwnerOnlyAcl(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(acl(), "NOT_RUN: the default file system has no ACL attribute view");
        Path directory = temp.resolve("keys");
        TestStores.load(TestStores.open(directory), SERVER);
        List<Path> created;
        try (Stream<Path> files = Files.list(directory)) {
            created = files.toList();
        }
        assertThat(created).hasSize(1);
        UserPrincipal current = FileSystems.getDefault().getUserPrincipalLookupService()
                .lookupPrincipalByName(TestStores.USER);
        for (Path path : List.of(directory, created.getFirst())) {
            List<AclEntry> entries = Files.getFileAttributeView(path, AclFileAttributeView.class).getAcl();
            assertThat(entries).as("ACL of %s", path.getFileName()).isNotEmpty().allSatisfy(entry -> {
                assertThat(entry.type()).isEqualTo(AclEntryType.ALLOW);
                assertThat(entry.principal()).isEqualTo(current);
            });
        }
    }

    static Stream<Arguments> widenedTargets() {
        return Stream.of(
                Arguments.argumentSet("file read", false, AclEntryPermission.READ_DATA),
                Arguments.argumentSet("file write", false, AclEntryPermission.WRITE_DATA),
                Arguments.argumentSet("folder read", true, AclEntryPermission.LIST_DIRECTORY),
                Arguments.argumentSet("folder write", true, AclEntryPermission.ADD_FILE));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9366")
    @ParameterizedTest
    @MethodSource("widenedTargets")
    @DisplayName("HK-035 (changed by SFR-020) ACL view: a key file or folder that grants read or write to another principal is read as it is: the same key is returned and the ACL and the file are left as they are")
    void widenedAclIsRead(boolean folder, AclEntryPermission permission, @TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(acl(), "NOT_RUN: the default file system has no ACL attribute view");
        Path directory = temp.resolve("keys");
        HostKeyStore store = TestStores.open(directory);
        TestStores.load(store, SERVER);
        Path file;
        try (Stream<Path> files = Files.list(directory)) {
            file = files.findFirst().orElseThrow();
        }
        Path target = folder ? directory : file;
        UserPrincipal everyone = anotherPrincipal();
        AclFileAttributeView view = Files.getFileAttributeView(target, AclFileAttributeView.class);
        List<AclEntry> widened = new ArrayList<>(view.getAcl());
        widened.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(everyone)
                .setPermissions(Set.of(permission)).build());
        view.setAcl(widened);
        byte[] before = Files.readAllBytes(file);
        List<AclEntry> aclBefore = view.getAcl();

        assertThat(TestStores.load(TestStores.open(directory), SERVER)).isNotNull();
        assertThat(Files.readAllBytes(file)).isEqualTo(before);
        assertThat(view.getAcl()).as("the widened ACL is not repaired").isEqualTo(aclBefore);
    }

    // HK-040 (audit2 S3: a key folder whose ACL has no entry at all is refused as TOO_OPEN) was removed by SFR-020: the ACL of an
    // existing folder is no longer looked at. An empty ACL of a path the hook has just created is still replaced (Protection.settle).

    // ---- HK-036 ----

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9367")
    @ParameterizedTest
    @ValueSource(strings = {"audit-keys", "./audit-keys", "../audit-keys", "~/audit-keys"})
    @DisplayName("HK-036 / HK-048 a relative key folder is refused with FOLDER_UNAVAILABLE and nothing is created")
    void relativeKeyFolderIsRefused(String relative) throws IOException {
        String name = relative.replace("audit-keys", "audit-keys-" + UUID.randomUUID());
        Path created = Path.of(name).toAbsolutePath().normalize();
        try {
            HostKeyStore store = TestStores.at(name, List.of());
            assertThatThrownBy(() -> store.load(SERVER)).isInstanceOfSatisfying(HostKeyException.class,
                    failure -> assertThat(failure.reason()).isEqualTo(HostKeyException.Reason.FOLDER_UNAVAILABLE));
            assertThat(created).doesNotExist();
        } finally {
            if (Files.exists(created)) {
                try (Stream<Path> all = Files.walk(created)) {
                    for (Path path : all.sorted(Comparator.reverseOrder()).toList()) {
                        Files.delete(path);
                    }
                }
            }
        }
    }
}
