// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.util.unit.DataSize;

/** The settings of the upload of test results: their defaults and the values that stop the start. */
@VeridgerKind("UNIT")
class TestIngestPropertiesTest {

    private static final String LIMITS = "ledger.tests.ingest: retention may not be negative, every other limit must be positive, "
            + "and shard-rows is at most 100000";

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1101")
    @Test
    void testIngestPropertiesValidatesEveryBoundaryAndProvidesDefaults() {
        TestIngestProperties defs = TestIngestProperties.defaults();
        assertThat(defs.budgetBytes()).isEqualTo(DataSize.ofGigabytes(2));
        assertThat(defs.shardRows()).isEqualTo(10_000);

        DataSize one = DataSize.ofBytes(1);
        Duration zero = Duration.ZERO;
        Duration oneHour = Duration.ofHours(1);
        assertThat(new TestIngestProperties(one, zero, oneHour, 1, 100_000).retention()).isZero();
        assertThatThrownBy(() -> new TestIngestProperties(DataSize.ofBytes(0), zero, oneHour, 1, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(LIMITS);
        assertThatThrownBy(() -> new TestIngestProperties(one, Duration.ofSeconds(-1), oneHour, 1, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(LIMITS);
        assertThatThrownBy(() -> new TestIngestProperties(one, zero, zero, 1, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(LIMITS);
        assertThatThrownBy(() -> new TestIngestProperties(one, zero, oneHour, 0, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(LIMITS);
        assertThatThrownBy(() -> new TestIngestProperties(one, zero, oneHour, 1, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(LIMITS);
        assertThatThrownBy(() -> new TestIngestProperties(one, zero, oneHour, 1, 100_001))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(LIMITS);

        // the deprecated setting of the files of one author is still accepted, whatever it holds, and changes nothing
        Binder old = new Binder(new MapConfigurationPropertySource(Map.of("ledger.tests.ingest.staged-per-author", "0",
                "ledger.tests.ingest.shard-rows", "7")));
        assertThat(old.bindOrCreate("ledger.tests.ingest", TestIngestProperties.class).shardRows()).isEqualTo(7);
    }
}
