// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.database.support.LedgerTestContext;

/** The directory that the attachments are stored in. It is one row of the installation, so the tests of this class share a database of their own. */
class AttachmentLocationRepositoryTest {

    private static LedgerTestContext ctx;
    private static AttachmentLocationRepository locations;

    @BeforeAll
    static void openDatabase() {
        ctx = LedgerTestContext.create();
        locations = ctx.bean(AttachmentLocationRepository.class);
    }

    @AfterAll
    static void closeDatabase() {
        ctx.close();
    }

    @Test
    @DisplayName("a new installation has no active directory and none registered; selecting a directory registers it once and makes it "
            + "the active one; selecting none keeps the registered ones and leaves no active one")
    void theActiveDirectory() {
        assertThat(locations.active()).isNull();
        assertThat(locations.registered()).isEmpty();

        ctx.tx(() -> {
            locations.select("loc-b", "D:/attachments/b");
            return null;
        });
        assertThat(locations.active()).isEqualTo("D:/attachments/b");
        ctx.tx(() -> {
            locations.select("loc-a", "C:/attachments/a");
            locations.select("loc-a", "C:/attachments/a");
            return null;
        });
        assertThat(locations.active()).isEqualTo("C:/attachments/a");
        assertThat(locations.registered()).containsExactly("C:/attachments/a", "D:/attachments/b");

        ctx.tx(() -> {
            locations.select("loc-none", null);
            return null;
        });
        assertThat(locations.active()).isNull();
        assertThat(locations.registered()).containsExactly("C:/attachments/a", "D:/attachments/b");
    }
}
