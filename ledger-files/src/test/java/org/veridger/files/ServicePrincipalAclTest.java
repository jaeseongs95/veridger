// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.files.FilesFixtures.OTHER;
import static org.veridger.files.FilesFixtures.OWNER;
import static org.veridger.files.FilesFixtures.allow;
import static org.veridger.files.FilesFixtures.deny;

import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.util.EnumSet;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The ACL entries of an owner-only and of a service-readable folder or file. */
@VeridgerKind("UNIT")
class ServicePrincipalAclTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5940")
    @Test
    @DisplayName("the owner-only ACL is one full-control ALLOW entry, inherited by the files and folders of a folder and not set on a file")
    void ownerOnly() {
        AclEntry folder = ServicePrincipalAcl.ownerOnly(OWNER, true).getFirst();

        assertThat(ServicePrincipalAcl.ownerOnly(OWNER, true)).hasSize(1);
        assertThat(folder.type()).isEqualTo(AclEntryType.ALLOW);
        assertThat(folder.principal()).isEqualTo(OWNER);
        assertThat(folder.permissions()).isEqualTo(EnumSet.allOf(AclEntryPermission.class));
        assertThat(folder.flags()).containsExactlyInAnyOrder(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT);
        assertThat(ServicePrincipalAcl.ownerOnly(OWNER, false)).singleElement().satisfies(file -> assertThat(file.flags()).isEmpty());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5941")
    @Test
    @DisplayName("the service-readable ACL adds a read entry for the service (folder read with traversal, file read without), unless the "
            + "service is the owner")
    void ownerAndService() {
        List<AclEntry> folder = ServicePrincipalAcl.ownerAndService(OWNER, OTHER, true);
        List<AclEntry> file = ServicePrincipalAcl.ownerAndService(OWNER, OTHER, false);

        assertThat(folder).hasSize(2);
        assertThat(folder.get(1).principal()).isEqualTo(OTHER);
        assertThat(folder.get(1).permissions()).isEqualTo(ServicePrincipalAcl.READ_FOLDER).contains(AclEntryPermission.EXECUTE);
        assertThat(file.get(1).permissions()).isEqualTo(ServicePrincipalAcl.READ_FILE).doesNotContain(AclEntryPermission.EXECUTE);
        assertThat(file.get(1).flags()).isEmpty();
        assertThat(ServicePrincipalAcl.ownerAndService(OWNER, OWNER, true)).isEqualTo(ServicePrincipalAcl.ownerOnly(OWNER, true));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5942")
    @Test
    @DisplayName("an entry is a service read only when it allows the service at most the read of a folder on a folder and of a file "
            + "on a file; metadata is harmless, data is not")
    void serviceReadAndHarmless() {
        assertThat(ServicePrincipalAcl.isServiceRead(allow(OTHER, ServicePrincipalAcl.READ_FOLDER), OTHER, true)).isTrue();
        assertThat(ServicePrincipalAcl.isServiceRead(allow(OTHER, ServicePrincipalAcl.READ_FOLDER), OTHER, false))
                .as("the right to run a file is no read of it").isFalse();
        assertThat(ServicePrincipalAcl.isServiceRead(allow(OTHER, ServicePrincipalAcl.READ_FILE), OTHER, true)).isTrue();
        assertThat(ServicePrincipalAcl.isServiceRead(allow(OTHER, ServicePrincipalAcl.READ_FILE), OTHER, false)).isTrue();
        assertThat(ServicePrincipalAcl.isServiceRead(allow(OTHER, EnumSet.of(AclEntryPermission.WRITE_DATA)), OTHER, true)).isFalse();
        assertThat(ServicePrincipalAcl.isServiceRead(allow(OWNER, ServicePrincipalAcl.READ_FILE), OTHER, false)).isFalse();
        assertThat(ServicePrincipalAcl.isServiceRead(deny(OTHER, AclEntryPermission.READ_DATA), OTHER, false)).isFalse();
        assertThat(ServicePrincipalAcl.HARMLESS).containsExactlyInAnyOrder(AclEntryPermission.READ_ATTRIBUTES, AclEntryPermission.READ_ACL,
                AclEntryPermission.SYNCHRONIZE);
        assertThat(ServicePrincipalAcl.READ_FILE).contains(AclEntryPermission.READ_DATA).containsAll(ServicePrincipalAcl.HARMLESS);
    }
}
