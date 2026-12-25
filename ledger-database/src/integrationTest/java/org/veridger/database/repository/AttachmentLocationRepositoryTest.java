// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.support.LedgerDataJdbcTest;

/** The directory that the attachments are stored in. It is one row of the installation. */
@VeridgerKind("INT")
@LedgerDataJdbcTest
class AttachmentLocationRepositoryTest {

    @Autowired
    private AttachmentLocationRepository locations;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7423")
    @Test
    @DisplayName("a new installation has no active directory and none registered; selecting a directory registers it once and makes it "
            + "the active one; selecting none keeps the registered ones and leaves no active one")
    void theActiveDirectory() {
        assertThat(locations.active()).isNull();
        assertThat(locations.registered()).isEmpty();

        locations.select("loc-b", "D:/attachments/b");
        assertThat(locations.active()).isEqualTo("D:/attachments/b");
        locations.select("loc-a", "C:/attachments/a");
        locations.select("loc-a", "C:/attachments/a");
        assertThat(locations.active()).isEqualTo("C:/attachments/a");
        assertThat(locations.registered()).containsExactly("C:/attachments/a", "D:/attachments/b");

        locations.select("loc-none", null);
        assertThat(locations.active()).isNull();
        assertThat(locations.registered()).containsExactly("C:/attachments/a", "D:/attachments/b");
    }
}
