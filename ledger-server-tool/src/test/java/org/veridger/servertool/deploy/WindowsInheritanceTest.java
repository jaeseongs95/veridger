// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.UserPrincipal;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.testing.RequiresNonPosixFileSystem;
import org.veridger.files.AclAccess;

@VeridgerKind("INT")
class WindowsInheritanceTest {

    @TempDir
    Path tmp;

    private final WindowsAccess access = new WindowsAccess();

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10749")
    @Test
    @RequiresNonPosixFileSystem
    @DisplayName("a grant typed by hand on the home brings no account to the closed folders below it and none from the folders "
            + "above to the home, also after the access of a folder was put back")
    void aGrantByHandOpensNothingElse() throws IOException, InterruptedException {
        UserPrincipal self = Files.getOwner(tmp);
        UserPrincipal users = account("BUILTIN\\Users");
        UserPrincipal service = account("NT AUTHORITY\\LOCAL SERVICE");
        List<AclEntry> closed = List.of(WindowsAccess.allow(self, WindowsAccess.FULL, true));
        List<AclEntry> forTheService = List.of(closed.getFirst(),
                WindowsAccess.allow(service, WindowsAccess.READ_EXECUTE, true));
        Path above = Files.createDirectory(tmp.resolve("above"));
        access.set(above, List.of(closed.getFirst(), WindowsAccess.allow(users, WindowsAccess.READ_EXECUTE, true)));
        // as the installer writes them
        Path home = Files.createDirectory(above.resolve("home"));
        access.set(home, closed);
        Path lib = Files.createDirectory(home.resolve("lib"));
        access.set(lib, forTheService);
        Path schemaUpdate = Files.createDirectory(lib.resolve("schema-update"));
        access.set(schemaUpdate, closed);
        Path secrets = Files.createDirectory(home.resolve("secrets"));
        access.set(secrets, closed);
        WindowsAccess.Saved saved = access.save(lib);
        access.set(lib, closed);
        access.restore(saved);

        grantByHand(home);
        grantByHand(lib);

        UserPrincipal guests = account("BUILTIN\\Guests");
        assertThat(principals(home)).containsExactlyInAnyOrder(self, guests);
        assertThat(principals(lib)).containsExactlyInAnyOrder(self, service, guests);
        assertThat(principals(schemaUpdate)).containsExactly(self);
        assertThat(principals(secrets)).containsExactly(self);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10750")
    @Test
    @RequiresNonPosixFileSystem
    @DisplayName("a folder keeps its entries when the folder above hands down the same ones, as SYSTEM and Administrators are "
            + "handed down to a home below a folder of theirs")
    void theEntriesThatTheFolderAboveAlsoHasStay() throws IOException {
        UserPrincipal self = Files.getOwner(tmp);
        List<AclEntry> closed = List.of(WindowsAccess.allow(self, WindowsAccess.FULL, true));
        Path above = Files.createDirectory(tmp.resolve("above"));
        access.set(above, closed);
        Path home = Files.createDirectory(above.resolve("home"));

        access.set(home, closed);

        assertThat(principals(home)).containsExactly(self);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWY09")
    @Test
    @RequiresNonPosixFileSystem
    @DisplayName("the owner of a folder writes an ACL that leaves it no entry, as a service does with its own folders, and the ACL "
            + "is protected all the same")
    void theOwnerProtectsAnAclThatLeavesItNoEntry() throws IOException, InterruptedException {
        UserPrincipal self = Files.getOwner(tmp);
        List<AclEntry> closed = List.of(WindowsAccess.allow(self, WindowsAccess.FULL, true));
        Path home = Files.createDirectory(tmp.resolve("home"));
        access.set(home, closed);
        Path keys = Files.createDirectory(home.resolve("keys"));
        List<AclEntry> forTheService = List.of(
                WindowsAccess.allow(account("NT AUTHORITY\\LOCAL SERVICE"), WindowsAccess.FULL, true));

        access.set(keys, forTheService);
        grantByHand(home);

        assertThat(AclAccess.read(keys)).isEqualTo(forTheService);
        access.set(keys, closed);
    }

    private UserPrincipal account(String name) throws IOException {
        return tmp.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName(name);
    }

    private static List<UserPrincipal> principals(Path path) throws IOException {
        return AclAccess.read(path).stream().map(AclEntry::principal).toList();
    }

    /** What an administrator types to open a folder and what is below it to another account (here the guests). */
    private static void grantByHand(Path folder) throws IOException, InterruptedException {
        String icacls = Path.of(Objects.requireNonNull(System.getenv("SystemRoot")), "System32", "icacls.exe").toString();
        Process process = new ProcessBuilder(icacls, folder.toString(), "/grant", "*S-1-5-32-546:(OI)(CI)(RX)")
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectErrorStream(true).start();
        assertThat(process.waitFor()).isZero();
    }
}
