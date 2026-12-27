// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.testing.Refusals.refusal;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ValidationReason;

/** DOM-034: a time a caller gives, with a zone, and its text in UTC. */
@VeridgerKind("UNIT")
class UtcInstantTest {

    @DisplayName("DOM-034: time input needs a zone and output ends in z")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2224")
    void dom034_timeInputNeedsAZoneAndOutputEndsInZ() {
        UtcInstant z = UtcInstant.parse("t", "2026-11-05T10:00:00Z");
        UtcInstant offset = UtcInstant.parse("t", "2026-11-05T19:00:00+09:00");
        assertThat(offset).isEqualTo(z);
        assertThat(z.toString()).isEqualTo("2026-11-05T10:00:00Z").endsWith("Z");
        assertThat(offset.toString()).endsWith("Z");
        assertThat(UtcInstant.parse("t", "2026-11-05T10:00:00.123456Z").toString()).endsWith("Z");
        for (String bad : new @Nullable String[] {"2026-11-05T10:00:00", "2026-11-05", "", "yesterday", null}) {
            assertThatThrownBy(() -> UtcInstant.parse("observed_at", bad)).satisfies(refusal("observed_at",
                    bad == null || bad.isEmpty() ? ValidationReason.REQUIRED : ValidationReason.MUST_BE_ISO_8601_INSTANT));
        }
    }
}
