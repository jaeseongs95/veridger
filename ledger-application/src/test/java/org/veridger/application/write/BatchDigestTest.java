// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.value.Sha256;

/** Which calls of {@code ledger_batch} are the same call sent again. */
@VeridgerKind("UNIT")
class BatchDigestTest {

    private static Sha256 savingACase(@Nullable String id, @Nullable Long expectedVersion) {
        return BatchDigest.of(List.of(new BatchOpInput.TestCaseSave("p1", id, expectedVersion, "UNIT", "Title", null, "Purpose",
                null, null, null, null, null, null, null, null, null, null, null, null, "a reason to save")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7723")
    @Test
    @DisplayName("a new test case with version 0 or a blank id is the same call as one without them; another version, an id, or an id of a control character is another call")
    void aNewCaseMayGiveVersionZeroOrABlankId() {
        Sha256 bare = savingACase(null, null);

        assertThat(savingACase(null, 0L)).isEqualTo(bare);
        assertThat(savingACase(" ", null)).isEqualTo(bare);
        assertThat(savingACase("", 0L)).isEqualTo(bare);

        assertThat(savingACase(null, 1L)).isNotEqualTo(bare);
        assertThat(savingACase("\t", null)).isNotEqualTo(bare);
        assertThat(savingACase("P1-TC-UNIT-0001", 0L)).isNotEqualTo(bare)
                .isNotEqualTo(savingACase("P1-TC-UNIT-0001", null));
    }
}
