// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.UserPrincipal;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.attachment.PrivateFiles;
import org.veridger.application.oauth.OAuthKeyStore;
import org.veridger.files.InstalledServices;
import org.veridger.files.ServiceRole;
import org.veridger.files.AclAccess;
import org.veridger.files.FileKind;
import org.veridger.files.ProcessAccount;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.WindowsServiceAccount;

/** Whom the private files of the servers are made for on a file system with ACLs: the account that the services run as. */
@VeridgerKind("UNIT")
class ServiceAccountFilesTest {

    private static final ServiceAccountProperties NETWORK_SERVICE =
            new ServiceAccountProperties(WindowsServiceAccount.NETWORK_SERVICE, "");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7854")
    @Test
    @DisplayName("an attachment key is the process account's, with read for the account that the settings name for the services")
    void theAttachmentKeyIsForTheAccountOfTheServices(@TempDir Path temp) throws IOException {
        assumeThat(FileKind.of(temp)).isEqualTo(FileKind.ACL);
        Path key = temp.resolve("key-0123456789abcdef");

        new PrivateFiles(NETWORK_SERVICE).writeNewKeyFile(key, new byte[32]);

        assertThat(AclAccess.read(key)).containsExactlyInAnyOrderElementsOf(ownerAndNetworkService(temp, false));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7855")
    @Test
    @DisplayName("an OAuth signing key and its folder are the process account's, with read for the account that the settings "
            + "name for the services")
    void theSigningKeyIsForTheAccountOfTheServices(@TempDir Path temp) throws IOException {
        assumeThat(FileKind.of(temp)).isEqualTo(FileKind.ACL);
        Path keys = temp.resolve("oauth-keys");

        String keyId = new OAuthKeyStore(NETWORK_SERVICE).prepareOnDisk(keys).getFirst().keyId();

        assertThat(AclAccess.read(keys)).containsExactlyInAnyOrderElementsOf(ownerAndNetworkService(temp, true));
        assertThat(AclAccess.read(keys.resolve(keyId + ".ed25519")))
                .containsExactlyInAnyOrderElementsOf(ownerAndNetworkService(temp, false));
    }

    private static List<AclEntry> ownerAndNetworkService(Path near, boolean directory) throws IOException {
        UserPrincipal owner = ProcessAccount.principal(near.getFileSystem());
        UserPrincipal service = new InstalledServices(WindowsServiceAccount.NETWORK_SERVICE, "")
                .principal(near.getFileSystem(), ServiceRole.MCP);
        return ServicePrincipalAcl.ownerAndService(owner, service, directory);
    }
}
