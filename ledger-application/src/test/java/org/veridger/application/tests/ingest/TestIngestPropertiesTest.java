// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.util.unit.DataSize;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The settings of the upload of test results: their defaults and the values that stop the start. */
@VeridgerKind("UNIT")
class TestIngestPropertiesTest {

    /** The settings that stop the start, by the name of their component. */
    private static List<String> refused(TestIngestProperties properties) {
        try (ValidatorFactory validators = Validation.buildDefaultValidatorFactory()) {
            return validators.getValidator().validate(properties).stream()
                    .map(violation -> violation.getPropertyPath().toString()).toList();
        }
    }

    private static TestIngestProperties withShardRows(int shardRows) {
        return new TestIngestProperties(DataSize.ofBytes(1), Duration.ZERO, Duration.ofHours(1), shardRows);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1101")
    @Test
    void testIngestPropertiesValidatesEveryBoundaryAndProvidesDefaults() {
        TestIngestProperties defs = TestIngestProperties.defaults();
        assertThat(defs.budgetBytes()).isEqualTo(DataSize.ofGigabytes(2));
        assertThat(defs.shardRows()).isEqualTo(10_000);

        DataSize one = DataSize.ofBytes(1);
        Duration zero = Duration.ZERO;
        Duration oneHour = Duration.ofHours(1);
        assertThat(new TestIngestProperties(one, zero, oneHour, 100_000).retention()).isZero();
        assertThat(refused(new TestIngestProperties(one, zero, oneHour, 100_000))).isEmpty();
        assertThatThrownBy(() -> new TestIngestProperties(DataSize.ofBytes(0), zero, oneHour, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ledger.tests.ingest.budget-bytes must be positive");
        assertThat(refused(new TestIngestProperties(one, Duration.ofSeconds(-1), oneHour, 1))).containsExactly("retention");
        assertThat(refused(new TestIngestProperties(one, zero, zero, 1))).containsExactly("abandonAfter");
        assertThat(refused(withShardRows(0))).containsExactly("shardRows");
        assertThat(refused(withShardRows(100_001))).containsExactly("shardRows");

        // the deprecated settings of the numbers of staged files are still accepted, whatever it holds, and changes nothing
        Binder old = new Binder(new MapConfigurationPropertySource(Map.of("ledger.tests.ingest.staged-per-author", "0",
                "ledger.tests.ingest.staged-per-project", "0",
                "ledger.tests.ingest.shard-rows", "7")));
        assertThat(old.bindOrCreate("ledger.tests.ingest", TestIngestProperties.class).shardRows()).isEqualTo(7);
    }
}
