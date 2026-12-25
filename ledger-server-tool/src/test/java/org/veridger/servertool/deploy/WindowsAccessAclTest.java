// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.UserPrincipal;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.AclAccess;
import org.veridger.files.FileKind;

/** The ACL of a folder of the installation is replaced, read before a run and put back after a failed one, on a file system with ACLs. */
@VeridgerKind("UNIT")
class WindowsAccessAclTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6333")
    @Test
    @DisplayName("a folder's ACL is replaced by the entries given, and a saved ACL is put back as it was found")
    void anAclIsReplacedAndPutBack(@TempDir Path temp) throws IOException {
        assumeTrue(FileKind.of(temp) == FileKind.ACL, "needs a file system with ACLs");
        Path folder = Files.createDirectory(temp.resolve("home"));
        WindowsAccess access = new WindowsAccess();
        UserPrincipal owner = Files.getOwner(folder);

        WindowsAccess.Saved saved = access.save(folder);
        access.set(folder, List.of(WindowsAccess.allow(owner, WindowsAccess.FULL, true)));
        List<AclEntry> replaced = AclAccess.read(folder);

        assertThat(saved.path()).isEqualTo(folder);
        assertThat(replaced).hasSize(1);
        assertThat(replaced.getFirst().principal()).isEqualTo(owner);

        access.restore(saved);

        assertThat(AclAccess.read(folder)).isEqualTo(saved.acl());
        access.restore(saved);
        assertThat(AclAccess.read(folder)).as("a path whose ACL is as it was is left as it is").isEqualTo(saved.acl());
    }
}
