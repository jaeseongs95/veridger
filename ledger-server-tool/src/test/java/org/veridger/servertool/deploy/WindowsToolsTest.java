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
class WindowsToolsTest {

    @TempDir
    Path tmp;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWY07")
    @Test
    @RequiresNonPosixFileSystem
    @DisplayName("a folder whose ACL was written takes no entry from the folders above when its ACL is changed by hand, and "
            + "what such a change had left below it goes away")
    void theEntriesOfTheFoldersAboveStayOut() throws IOException, InterruptedException {
        UserPrincipal self = Files.getOwner(tmp);
        UserPrincipal users = tmp.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName("BUILTIN\\Users");
        Path above = Files.createDirectory(tmp.resolve("above"));
        AclAccess.set(above, List.of(WindowsAccess.allow(self, WindowsAccess.FULL, true),
                WindowsAccess.allow(users, WindowsAccess.READ_EXECUTE, true)));
        Path home = Files.createDirectory(above.resolve("home"));
        Path logs = Files.createDirectory(home.resolve("logs"));
        UserPrincipal service = tmp.getFileSystem().getUserPrincipalLookupService()
                .lookupPrincipalByName("NT AUTHORITY\\LOCAL SERVICE");
        List<AclEntry> closed = List.of(WindowsAccess.allow(self, WindowsAccess.FULL, true));
        // as the installer writes them: a folder below the home has the entries of the home and one of its service
        AclAccess.set(home, closed);
        AclAccess.set(logs, List.of(closed.getFirst(), WindowsAccess.allow(service, WindowsAccess.MODIFY, true)));
        Path log = Files.writeString(logs.resolve("service.log"), "line");
        // the state of an installation on which the access was changed by hand
        grantByHand(home);
        assertThat(principals(log)).contains(users);

        AclAccess.set(home, closed);
        DeployTestBeans.tools().keepOutInherited(home);

        assertThat(principals(log)).containsOnly(self, service);
        grantByHand(home);
        assertThat(principals(home)).doesNotContain(users);
        assertThat(principals(log)).containsOnly(self, service);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWY08")
    @Test
    @RequiresNonPosixFileSystem
    @DisplayName("a folder keeps its entries when the folder above hands down the same ones, as SYSTEM and Administrators are "
            + "handed down to a home below a folder of theirs")
    void theEntriesThatTheFolderAboveAlsoHasStay() throws IOException {
        UserPrincipal self = Files.getOwner(tmp);
        List<AclEntry> closed = List.of(WindowsAccess.allow(self, WindowsAccess.FULL, true));
        Path above = Files.createDirectory(tmp.resolve("above"));
        AclAccess.set(above, closed);
        Path home = Files.createDirectory(above.resolve("home"));
        AclAccess.set(home, closed);

        DeployTestBeans.tools().keepOutInherited(home);

        assertThat(principals(home)).containsExactly(self);
    }

    private static List<UserPrincipal> principals(Path path) throws IOException {
        return AclAccess.read(path).stream().map(AclEntry::principal).toList();
    }

    /** What an administrator types to open the folder to another account (here the guests). */
    private static void grantByHand(Path folder) throws IOException, InterruptedException {
        String icacls = Path.of(Objects.requireNonNull(System.getenv("SystemRoot")), "System32", "icacls.exe").toString();
        Process process = new ProcessBuilder(icacls, folder.toString(), "/grant", "*S-1-5-32-546:(RX)")
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectErrorStream(true).start();
        assertThat(process.waitFor()).isZero();
    }
}
