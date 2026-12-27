// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalNotFoundException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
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
import org.veridger.testing.files.FaultFileSystem;
import org.veridger.testing.files.FaultFileSystem.Operation;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.files.AclAccess;
import org.veridger.files.FileKind;
import org.veridger.files.ProcessAccount;

/**
 * OCV-12 to OCV-20: what the signing key store does when the file system fails it or is not private, with the faults put
 * into the host's own file system ({@link FaultFileSystem}): each failure is an {@code OAUTH_KEY_STORAGE_*} refusal that
 * names the kind of failure or what is unsafe, never a stack trace or a half-written key, and nothing signs after it.
 * Where the host's kind of file system decides (POSIX modes or ACLs), the test states what each kind does.
 */
@VeridgerKind("UNIT")
class OAuthKeyStoreFaultTest {

    /** Whether the volume of the temporary folder of the tests has ACLs (else it has POSIX modes). */
    private static final boolean ACL_HOST = aclVolume(Path.of(System.getProperty("java.io.tmpdir")));

    private static boolean aclVolume(Path folder) {
        try {
            return FileKind.of(folder) == FileKind.ACL;
        } catch (IOException unknown) {
            throw new UncheckedIOException(unknown);
        }
    }

    @TempDir
    Path temp;

    private final FaultFileSystem fs = new FaultFileSystem(FileSystems.getDefault());

    private static Predicate<Path> named(String suffix) {
        return path -> path.getFileName().toString().endsWith(suffix);
    }

    /** The second time the predicate holds (the first is let through). */
    private static Predicate<Path> second(Predicate<Path> on) {
        AtomicInteger seen = new AtomicInteger();
        return path -> on.test(path) && seen.incrementAndGet() == 2;
    }

    private static List<String> filesIn(Path directory) throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    private static void refused(ThrowingCallable call, InfrastructureCode code, String argument) {
        assertThatThrownBy(call).isInstanceOfSatisfying(InfrastructureException.class, failure -> {
            assertThat(failure.code()).isEqualTo(code);
            assertThat(failure.args()).containsExactly(argument);
        });
    }

    private static void nothingSigns(OAuthKeyStore store) {
        refused(store::requireActiveSigningMaterial, InfrastructureCode.OAUTH_SIGNING_KEY_UNUSABLE, "oauth-active-key");
    }

    /** A key directory with one valid key, prepared on the host without faults. */
    private Path directoryWithAKey() {
        Path keys = temp.resolve("keys");
        assertThat(new OAuthKeyStore(ServiceAccounts.DEFAULT).prepareOnDisk(keys)).hasSize(1);
        return keys;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0975")
    @Test
    @DisplayName("OCV-12: a key directory that is a symbolic link is OAUTH_KEY_STORAGE_UNSAFE before anything is made in it or behind it")
    void aLinkedKeyDirectoryIsUnsafe() throws IOException {
        // the folder the link points at: seen through the link, the store must not use it
        Path keys = OwnerOnly.directory(temp.resolve("keys"));
        fs.links(path -> path.equals(keys));
        OAuthKeyStore store = new OAuthKeyStore(ServiceAccounts.DEFAULT);

        refused(() -> store.prepareOnDisk(fs.wrap(keys)), InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE,
                "oauth key directory must not be a symbolic link");
        assertThat(filesIn(keys)).isEmpty();
        nothingSigns(store);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0971")
    @Test
    @DisplayName("OCV-13: a key directory that cannot be created is OAUTH_KEY_STORAGE_IO_ERROR naming IOException, and no directory is left")
    void aKeyDirectoryThatCannotBeMadeIsAnIoError() {
        Path keys = temp.resolve("keys");
        fs.failing(Operation.CREATE_DIRECTORY, path -> path.equals(keys));
        OAuthKeyStore store = new OAuthKeyStore(ServiceAccounts.DEFAULT);

        refused(() -> store.prepareOnDisk(fs.wrap(keys)), InfrastructureCode.OAUTH_KEY_STORAGE_IO_ERROR, "IOException");
        assertThat(fs.calls()).containsExactly("CREATE_DIRECTORY keys");
        assertThat(keys).doesNotExist();
        nothingSigns(store);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0980")
    @Test
    @DisplayName("OCV-14: a key directory that cannot be listed is OAUTH_KEY_STORAGE_IO_ERROR; the key in it stays as it was and no new key is made")
    void aKeyDirectoryThatCannotBeListedIsAnIoError() throws IOException {
        Path keys = directoryWithAKey();
        List<String> before = filesIn(keys);
        String keyText = Files.readString(keys.resolve(before.getFirst()), StandardCharsets.UTF_8);
        fs.failing(Operation.LIST, path -> path.equals(keys));
        OAuthKeyStore store = new OAuthKeyStore(ServiceAccounts.DEFAULT);

        refused(() -> store.prepareOnDisk(fs.wrap(keys)), InfrastructureCode.OAUTH_KEY_STORAGE_IO_ERROR, "IOException");
        assertThat(filesIn(keys)).isEqualTo(before);
        assertThat(Files.readString(keys.resolve(before.getFirst()), StandardCharsets.UTF_8)).isEqualTo(keyText);
        nothingSigns(store);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0977")
    @Test
    @DisplayName("OCV-15: a key file that is a symbolic link is OAUTH_KEY_STORAGE_UNSAFE and is not read")
    void aLinkedKeyFileIsUnsafe() {
        Path keys = directoryWithAKey();
        fs.links(named(".ed25519")).failing(Operation.READ, named(".ed25519"));
        OAuthKeyStore store = new OAuthKeyStore(ServiceAccounts.DEFAULT);

        refused(() -> store.prepareOnDisk(fs.wrap(keys)), InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE,
                "oauth key file must not be a symbolic link");
        assertThat(fs.calls()).as("the link was refused before it was read").isEmpty();
        nothingSigns(store);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0976")
    @Test
    @DisplayName("OCV-16: a key file that cannot be read is OAUTH_KEY_STORAGE_IO_ERROR naming IOException, and no other key is made in its place")
    void anUnreadableKeyFileIsAnIoError() throws IOException {
        Path keys = directoryWithAKey();
        List<String> before = filesIn(keys);
        fs.failing(Operation.READ, named(".ed25519"));
        OAuthKeyStore store = new OAuthKeyStore(ServiceAccounts.DEFAULT);

        refused(() -> store.prepareOnDisk(fs.wrap(keys)), InfrastructureCode.OAUTH_KEY_STORAGE_IO_ERROR, "IOException");
        assertThat(filesIn(keys)).isEqualTo(before);
        nothingSigns(store);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0973")
    @Test
    @DisplayName("OCV-17: a new key whose file cannot be made, looked at or moved into place is OAUTH_KEY_STORAGE_IO_ERROR and leaves neither a temporary file nor a key file")
    void aNewKeyThatCannotBeStoredLeavesNothing() throws IOException {
        List<Operation> faulted = new ArrayList<>(List.of(Operation.WRITE, Operation.READ_ATTRIBUTES));
        if (!ACL_HOST) {
            // on an ACL host the file is renamed by its open handle, which no file system of the JDK sees
            faulted.add(Operation.MOVE);
        }
        for (Operation operation : faulted) {
            // owner-only like the folders the store makes, so that the fault and not the folder is what is refused
            Path keys = OwnerOnly.directory(temp.resolve(operation.name()));
            FaultFileSystem failing = new FaultFileSystem(FileSystems.getDefault()).failing(operation, named(".tmp"));
            OAuthKeyStore store = new OAuthKeyStore(ServiceAccounts.DEFAULT);

            refused(() -> store.prepareOnDisk(failing.wrap(keys)), InfrastructureCode.OAUTH_KEY_STORAGE_IO_ERROR,
                    "IOException");
            assertThat(failing.calls()).as("%s", operation).hasSize(1)
                    .allMatch(call -> call.startsWith(operation + " "));
            assertThat(filesIn(keys)).as("%s", operation).isEmpty();
            nothingSigns(store);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7094")
    @Test
    @DisplayName("a file of another account that takes the path of the new key file, before it is written or before it is moved, neither gets the key nor becomes the key file")
    void anotherFileIsNeverTheKeyFile() throws IOException {
        Path foreign = Files.writeString(temp.resolve("foreign"), "of another account");
        Path written = OwnerOnly.directory(temp.resolve("written"));
        Predicate<Path> secondOpen = second(named(".tmp"));
        fs.failing(Operation.WRITE, path -> {
            if (secondOpen.test(path)) {
                standIn(path, foreign);
            }
            return false;
        });
        assertThat(new OAuthKeyStore(ServiceAccounts.DEFAULT).prepareOnDisk(fs.wrap(written))).hasSize(1);
        assertThat(foreign).hasContent("of another account");

        Path moved = OwnerOnly.directory(temp.resolve("moved"));
        FaultFileSystem swapping = new FaultFileSystem(FileSystems.getDefault()).swapsBeforeMove("of another account");
        OAuthKeyStore store = new OAuthKeyStore(ServiceAccounts.DEFAULT);
        if (ACL_HOST) {
            // the open handle keeps every other file out
            assertThat(store.prepareOnDisk(swapping.wrap(moved))).hasSize(1);
        } else {
            refused(() -> store.prepareOnDisk(swapping.wrap(moved)), InfrastructureCode.OAUTH_KEY_STORAGE_IO_ERROR,
                    "FileSystemException");
            nothingSigns(store);
        }
    }

    private static void standIn(Path path, Path foreign) {
        try {
            Files.delete(path);
            Files.createLink(path, foreign);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0974")
    @Test
    @DisplayName("OCV-18: a new key file that stays readable by another account after its access was set is OAUTH_KEY_STORAGE_UNSAFE, and the file is removed before the key is used")
    void aNewKeyFileThatStaysExposedIsRemoved() throws IOException {
        // the folder is private, so the only exposure is the one of the new file
        Path keys = OwnerOnly.directory(temp.resolve("exposed-file"));
        fs.exposed(named(".tmp"));
        OAuthKeyStore store = new OAuthKeyStore(ServiceAccounts.DEFAULT);

        refused(() -> store.prepareOnDisk(fs.wrap(keys)), InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE,
                "newly created oauth key file is exposed");
        assertThat(filesIn(keys)).isEmpty();
        nothingSigns(store);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0981")
    @Test
    @DisplayName("OCV-19: an existing key directory that stays readable by another account is OAUTH_KEY_STORAGE_UNSAFE on every file system; on an ACL host a directory whose wider ACL can be replaced is tightened and accepted")
    void anExposedKeyDirectory() throws IOException {
        Path keys = OwnerOnly.directory(temp.resolve("exposed-directory"));
        fs.exposed(path -> path.equals(keys));
        OAuthKeyStore store = new OAuthKeyStore(ServiceAccounts.DEFAULT);

        refused(() -> store.prepareOnDisk(fs.wrap(keys)), InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE,
                "oauth key directory permissions are exposed");
        assertThat(filesIn(keys)).isEmpty();
        nothingSigns(store);

        if (ACL_HOST) {
            Path fixable = Files.createDirectory(temp.resolve("tightened-directory"));
            grantReadToEveryone(fixable);
            OAuthKeyStore tightened = new OAuthKeyStore(ServiceAccounts.DEFAULT);
            List<LoadedKey> loaded = tightened.prepareOnDisk(fixable);
            assertThat(loaded).hasSize(1);
            assertThat(filesIn(fixable)).containsExactly(loaded.getFirst().keyId() + ".ed25519");
            assertThat(tightened.requireActiveSigningMaterial().keyId()).isEqualTo(loaded.getFirst().keyId());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0982")
    @Test
    @DisplayName("real directory links or NTFS junctions at the key directory or an ancestor are OAUTH_KEY_STORAGE_UNSAFE without touching the outside target")
    void realDirectoryLinkOrJunctionIsRefusedAtTargetAndAncestor() throws IOException {
        Path outsideTarget = Files.createDirectory(temp.resolve("outside-target"));
        List<AclEntry> aclBefore = ACL_HOST ? AclAccess.read(outsideTarget) : null;
        Path linkedDir = temp.resolve("linked-keys");
        createDirectoryLink(linkedDir, outsideTarget);
        try {
            OAuthKeyStore targetStore = new OAuthKeyStore(ServiceAccounts.DEFAULT);
            refused(() -> targetStore.prepareOnDisk(linkedDir), InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE,
                    "oauth key directory must not be a symbolic link");
            assertThat(filesIn(outsideTarget)).isEmpty();
            nothingSigns(targetStore);
            if (ACL_HOST) {
                assertThat(AclAccess.read(outsideTarget)).isEqualTo(aclBefore);
            }

            OAuthKeyStore ancestorStore = new OAuthKeyStore(ServiceAccounts.DEFAULT);
            Path nestedBelowLink = linkedDir.resolve("nested").resolve("keys");
            refused(() -> ancestorStore.prepareOnDisk(nestedBelowLink), InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE,
                    "oauth key directory must not traverse a symbolic link");
            assertThat(filesIn(outsideTarget)).isEmpty();
            nothingSigns(ancestorStore);
        } finally {
            Files.deleteIfExists(linkedDir);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7095")
    @Test
    @DisplayName("a key directory whose path steps back over a directory link is OAUTH_KEY_STORAGE_UNSAFE, and no key is made on either "
            + "side of the link")
    void aStepBackOverALinkIsRefused() throws IOException {
        Path outside = Files.createDirectories(temp.resolve("outside").resolve("deep"));
        Path link = temp.resolve("link");
        createDirectoryLink(link, outside);
        OAuthKeyStore store = new OAuthKeyStore(ServiceAccounts.DEFAULT);

        refused(() -> store.prepareOnDisk(link.resolve("..").resolve("keys")), InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE,
                "oauth key directory must not traverse a symbolic link");

        assertThat(temp.resolve("keys")).doesNotExist();
        assertThat(outside.resolveSibling("keys")).doesNotExist();
        nothingSigns(store);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0972")
    @Test
    @DisplayName("an existing key file with exposed permissions or a non-regular entry named *.ed25519 is OAUTH_KEY_STORAGE_UNSAFE and nothing signs")
    void exposedOrNonRegularExistingKeyFileIsRefused() throws IOException {
        Path keys = directoryWithAKey();
        Path keyFile = keys.resolve(filesIn(keys).getFirst());
        if (ACL_HOST) {
            grantReadToEveryone(keyFile);
        } else {
            Files.setPosixFilePermissions(keyFile, PosixFilePermissions.fromString("rw-r--r--"));
        }

        OAuthKeyStore exposedStore = new OAuthKeyStore(ServiceAccounts.DEFAULT);
        refused(() -> exposedStore.prepareOnDisk(keys), InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE,
                "oauth key file permissions are exposed");
        nothingSigns(exposedStore);

        Path dirWithSubdirKey = OwnerOnly.directory(temp.resolve("subdir-key"));
        Files.createDirectory(dirWithSubdirKey.resolve("fake.ed25519"));
        OAuthKeyStore nonRegularStore = new OAuthKeyStore(ServiceAccounts.DEFAULT);
        refused(() -> nonRegularStore.prepareOnDisk(dirWithSubdirKey), InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE,
                "oauth key file must be a regular file");
        nothingSigns(nonRegularStore);
    }

    private static void grantReadToEveryone(Path path) throws IOException {
        UserPrincipal everyone = org.veridger.files.ServicePrincipalAcl.principal(
                FileSystems.getDefault(), org.veridger.files.WellKnownAccount.EVERYONE,
                org.veridger.files.WellKnownAccounts.host());
        AclFileAttributeView view = Files.getFileAttributeView(path, AclFileAttributeView.class);
        List<AclEntry> widened = new ArrayList<>(view.getAcl());
        widened.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(everyone)
                .setPermissions(Set.of(AclEntryPermission.READ_DATA)).build());
        view.setAcl(widened);
    }

    private static void createDirectoryLink(Path link, Path target) throws IOException {
        org.veridger.testing.DirectoryLinks.createDirectoryLink(link, target);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0979")
    @Test
    @DisplayName("OCV-20: with ACLs, an account of the key ACL that the file system does not know is OAUTH_KEY_STORAGE_UNSAFE naming it (this process, the service) and a lookup that fails is OAUTH_KEY_STORAGE_IO_ERROR; on POSIX no account is looked up and a key is made")
    void accountsOfTheKeyAcl() {
        String process = ProcessAccount.name().orElseThrow();
        record Case(String directory, Function<String, @Nullable IOException> lookup, InfrastructureCode code,
                String argument) {
        }
        List<Case> cases = List.of(
                new Case("process-unknown", name -> name.equals(process) ? new UserPrincipalNotFoundException(name)
                        : null, InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE,
                        "the account of this process is not known to the file system"),
                new Case("process-failing", name -> name.equals(process) ? new IOException("lookup failed") : null,
                        InfrastructureCode.OAUTH_KEY_STORAGE_IO_ERROR, "IOException"),
                new Case("service-unknown", name -> name.equals(process) ? null : new UserPrincipalNotFoundException(name),
                        InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE, "the service account is not known to the file system"),
                new Case("service-failing", name -> name.equals(process) ? null : new IOException("lookup failed"),
                        InfrastructureCode.OAUTH_KEY_STORAGE_IO_ERROR, "IOException"));
        for (Case each : cases) {
            Path keys = temp.resolve(each.directory());
            FaultFileSystem lookups = new FaultFileSystem(FileSystems.getDefault()).lookups(each.lookup());
            OAuthKeyStore store = new OAuthKeyStore(ServiceAccounts.DEFAULT);
            if (ACL_HOST) {
                assertThatThrownBy(() -> store.prepareOnDisk(lookups.wrap(keys)))
                        .isInstanceOfSatisfying(InfrastructureException.class, ex -> {
                            assertThat(ex.code()).isEqualTo(each.code());
                            assertThat(ex.args()).containsExactly(each.argument());
                            assertThat(ex.getCause()).isNotNull();
                            if (each.code() == InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE) {
                                assertThat(ex.getCause()).isInstanceOf(UserPrincipalNotFoundException.class);
                            }
                        });
                assertThat(lookups.calls()).as(each.directory()).hasSize(1).allMatch(call -> call.startsWith("LOOKUP "));
                nothingSigns(store);
            } else {
                assertThat(store.prepareOnDisk(lookups.wrap(keys))).as(each.directory()).hasSize(1);
                assertThat(lookups.calls()).as(each.directory()).isEmpty();
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEW-d13-2")
    @Test
    @DisplayName("a key file that another file replaces between its check and the read is not read, and nothing signs")
    void aKeyFileSwappedInBeforeTheReadIsRefused() throws IOException {
        Path keys = directoryWithAKey();
        Path key = keys.resolve(filesIn(keys).getFirst());
        Path other = OwnerOnly.file(temp.resolve("other-key"), Files.readString(key, StandardCharsets.UTF_8));
        fs.before(Operation.READ, path -> Files.move(other, path, StandardCopyOption.REPLACE_EXISTING));
        OAuthKeyStore store = new OAuthKeyStore(ServiceAccounts.DEFAULT);

        refused(() -> store.prepareOnDisk(fs.wrap(keys)), InfrastructureCode.OAUTH_KEY_STORAGE_IO_ERROR, "FileSystemException");
        assertThat(other).as("the other file took the place of the key").doesNotExist();
        nothingSigns(store);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0978")
    @Test
    @DisplayName("prepareOnDisk creates missing parent directories, ignores non-key files, and rejects non-directory or reparse targets and canonical mismatches")
    void prepareOnDiskCreatesMissingParentsAndRejectsNonDirectoryOtherAndCanonicalMismatches() throws IOException {
        // 1. Missing nested parent directory is created automatically and non-.ed25519 files are ignored
        Path nestedKeys = temp.resolve("deep").resolve("nested").resolve("keys");
        OAuthKeyStore nestedStore = new OAuthKeyStore(ServiceAccounts.DEFAULT);
        List<LoadedKey> created = nestedStore.prepareOnDisk(nestedKeys);
        assertThat(created).hasSize(1);
        Files.writeString(nestedKeys.resolve("README.txt"), "unrelated", StandardCharsets.UTF_8);
        OAuthKeyStore reloadStore = new OAuthKeyStore(ServiceAccounts.DEFAULT);
        assertThat(reloadStore.prepareOnDisk(nestedKeys)).containsExactlyElementsOf(created);

        // 2. Existing regular file at key directory path is refused as not a directory
        Path fileAsDir = Files.writeString(temp.resolve("keys-as-file"), "plain", StandardCharsets.UTF_8);
        OAuthKeyStore fileStore = new OAuthKeyStore(ServiceAccounts.DEFAULT);
        refused(() -> fileStore.prepareOnDisk(fileAsDir), InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE,
                "oauth key path is not a directory");
        nothingSigns(fileStore);

        // 3. Existing directory or ancestor reported as reparse/other is refused
        Path otherTarget = OwnerOnly.directory(temp.resolve("other-target"));
        FaultFileSystem otherTargetFs = new FaultFileSystem(FileSystems.getDefault())
                .others(p -> p.equals(otherTarget));
        OAuthKeyStore otherTargetStore = new OAuthKeyStore(ServiceAccounts.DEFAULT);
        refused(() -> otherTargetStore.prepareOnDisk(otherTargetFs.wrap(otherTarget)),
                InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE, "oauth key directory must not be a symbolic link");
        nothingSigns(otherTargetStore);

        Path otherAncestor = Files.createDirectory(temp.resolve("other-ancestor"));
        FaultFileSystem otherAncestorFs = new FaultFileSystem(FileSystems.getDefault())
                .others(p -> p.equals(otherAncestor));
        OAuthKeyStore otherAncestorStore = new OAuthKeyStore(ServiceAccounts.DEFAULT);
        refused(() -> otherAncestorStore.prepareOnDisk(otherAncestorFs.wrap(otherAncestor.resolve("keys"))),
                InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE,
                "oauth key directory must not traverse a symbolic link");
        nothingSigns(otherAncestorStore);

        // 4. Settled directory verification catches post-creation link, other, non-directory, and canonical mismatch
        int settledReadCall = ACL_HOST ? 4 : 2;
        Path settledLink = temp.resolve("settled-link");
        FaultFileSystem settledLinkFs = new FaultFileSystem(FileSystems.getDefault())
                .links(FaultFileSystem.nth(settledReadCall, p -> p.equals(settledLink)));
        refused(() -> new OAuthKeyStore(ServiceAccounts.DEFAULT).prepareOnDisk(settledLinkFs.wrap(settledLink)),
                InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE, "oauth key directory must not be a symbolic link");

        Path settledOther = temp.resolve("settled-other");
        FaultFileSystem settledOtherFs = new FaultFileSystem(FileSystems.getDefault())
                .others(FaultFileSystem.nth(settledReadCall, p -> p.equals(settledOther)));
        refused(() -> new OAuthKeyStore(ServiceAccounts.DEFAULT).prepareOnDisk(settledOtherFs.wrap(settledOther)),
                InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE, "oauth key directory must not be a symbolic link");

        Path settledNonDir = temp.resolve("settled-nondir");
        FaultFileSystem settledNonDirFs = new FaultFileSystem(FileSystems.getDefault())
                .nonDirectories(FaultFileSystem.nth(settledReadCall, p -> p.equals(settledNonDir)));
        refused(() -> new OAuthKeyStore(ServiceAccounts.DEFAULT).prepareOnDisk(settledNonDirFs.wrap(settledNonDir)),
                InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE, "oauth key path is not a directory");

        Path outsideDir = Files.createDirectory(temp.resolve("outside-canonical"));
        Path settledCanonical = OwnerOnly.directory(temp.resolve("settled-canonical"));
        FaultFileSystem settledCanonicalFs = new FaultFileSystem(FileSystems.getDefault())
                .realPaths((p, opts) -> p.equals(settledCanonical) && opts.length == 0 ? outsideDir : null);
        refused(() -> new OAuthKeyStore(ServiceAccounts.DEFAULT).prepareOnDisk(settledCanonicalFs.wrap(settledCanonical)),
                InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE,
                "oauth key directory must not traverse a symbolic link");

        // 5. Key file reported as reparse/other or resolving to a different canonical path is refused
        Path keysWithFile = directoryWithAKey();
        FaultFileSystem otherFileFs = new FaultFileSystem(FileSystems.getDefault()).others(named(".ed25519"));
        refused(() -> new OAuthKeyStore(ServiceAccounts.DEFAULT).prepareOnDisk(otherFileFs.wrap(keysWithFile)),
                InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE, "oauth key file must not be a symbolic link");

        FaultFileSystem canonicalFileFs = new FaultFileSystem(FileSystems.getDefault())
                .realPaths((p, opts) -> p.getFileName() != null && p.getFileName().toString().endsWith(".ed25519")
                        && opts.length == 0 ? outsideDir.resolve("decoy.ed25519") : null);
        refused(() -> new OAuthKeyStore(ServiceAccounts.DEFAULT).prepareOnDisk(canonicalFileFs.wrap(keysWithFile)),
                InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE, "oauth key file must not be a symbolic link");
    }
}
