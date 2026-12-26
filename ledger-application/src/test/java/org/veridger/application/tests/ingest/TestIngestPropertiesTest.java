// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.springframework.util.unit.DataSize;

/** The settings of the upload of test results: their defaults and the values that stop the start. */
@VeridgerKind("UNIT")
class TestIngestPropertiesTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1101")
    @Test
    void testIngestPropertiesValidatesEveryBoundaryAndProvidesDefaults() {
        TestIngestProperties defs = TestIngestProperties.defaults();
        assertThat(defs.budgetBytes()).isEqualTo(DataSize.ofGigabytes(2));
        assertThat(defs.shardRows()).isEqualTo(10_000);

        DataSize one = DataSize.ofBytes(1);
        Duration zero = Duration.ZERO;
        Duration oneHour = Duration.ofHours(1);
        assertThatThrownBy(() -> new TestIngestProperties(DataSize.ofBytes(0), zero, oneHour, 1, 1, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("ledger.tests.ingest: every limit must be positive");
        assertThatThrownBy(() -> new TestIngestProperties(one, Duration.ofSeconds(-1), oneHour, 1, 1, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("ledger.tests.ingest: every limit must be positive");
        assertThatThrownBy(() -> new TestIngestProperties(one, zero, zero, 1, 1, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("ledger.tests.ingest: every limit must be positive");
        assertThatThrownBy(() -> new TestIngestProperties(one, zero, oneHour, 0, 1, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("ledger.tests.ingest: every limit must be positive");
        assertThatThrownBy(() -> new TestIngestProperties(one, zero, oneHour, 1, 0, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("ledger.tests.ingest: every limit must be positive");
        assertThatThrownBy(() -> new TestIngestProperties(one, zero, oneHour, 1, 1, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("ledger.tests.ingest: every limit must be positive");
        assertThatThrownBy(() -> new TestIngestProperties(one, zero, oneHour, 1, 1, 100_001))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("ledger.tests.ingest: every limit must be positive");
    }
}
