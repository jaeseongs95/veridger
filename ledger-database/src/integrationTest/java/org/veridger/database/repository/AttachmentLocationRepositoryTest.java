// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.support.LedgerTestContext;

/** The directory that the attachments are stored in. It is one row of the installation, so the tests of this class share a database of their own. */
@VeridgerKind("INT")
class AttachmentLocationRepositoryTest {

    private static @Nullable LedgerTestContext ctx;
    private static @Nullable AttachmentLocationRepository locations;

    private static void txVoid(Runnable work) {
        LedgerTestContext current = ctx;
        if (current == null) {
            throw new IllegalStateException("ctx");
        }
        current.txVoid(work);
    }

    private static AttachmentLocationRepository locations() {
        return Objects.requireNonNull(locations, "locations");
    }

    @BeforeAll
    static void openDatabase() {
        LedgerTestContext created = LedgerTestContext.create();
        ctx = created;
        locations = created.bean(AttachmentLocationRepository.class);
    }

    @AfterAll
    static void closeDatabase() {
        if (ctx != null) {
            ctx.close();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7423")
    @Test
    @DisplayName("a new installation has no active directory and none registered; selecting a directory registers it once and makes it "
            + "the active one; selecting none keeps the registered ones and leaves no active one")
    void theActiveDirectory() {
        assertThat(locations().active()).isNull();
        assertThat(locations().registered()).isEmpty();

        txVoid(() -> locations().select("loc-b", "D:/attachments/b"));
        assertThat(locations().active()).isEqualTo("D:/attachments/b");
        txVoid(() -> {
            locations().select("loc-a", "C:/attachments/a");
            locations().select("loc-a", "C:/attachments/a");
        });
        assertThat(locations().active()).isEqualTo("C:/attachments/a");
        assertThat(locations().registered()).containsExactly("C:/attachments/a", "D:/attachments/b");

        txVoid(() -> locations().select("loc-none", null));
        assertThat(locations().active()).isNull();
        assertThat(locations().registered()).containsExactly("C:/attachments/a", "D:/attachments/b");
    }
}
