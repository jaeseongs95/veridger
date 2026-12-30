// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * The limits of the bulk upload of test results ({@code ledger.tests.ingest.*}). Its budget is its own and never counts against
 * the budget of the attachments.
 *
 * @param budgetBytes        the declared bytes of all uploaded test files whose bytes are kept, together (default 2GB)
 * @param retention          how long the bytes of a file are kept after it was read or refused (default 30 days); its row, SHA-256
 *                           and parser version are kept for good
 * @param abandonAfter       how long a run whose file was not published may stay open (default 24 hours): then the run is
 *                           ABANDONED and its bytes are deleted
 * @param shardRows          how many results are written in one transaction while a file is read (default 10000)
 */
@Validated
@ConfigurationProperties(prefix = "ledger.tests.ingest")
public record TestIngestProperties(@DefaultValue("2GB") DataSize budgetBytes,
        @DefaultValue("30d") @DurationMin(nanos = 0) Duration retention,
        @DefaultValue("24h") @DurationMin(nanos = 1) Duration abandonAfter,
        @DefaultValue("10000") @Min(1) @Max(100_000) int shardRows) {

    public TestIngestProperties {
        // there is no constraint of Jakarta Validation for a data size
        if (budgetBytes.toBytes() < 1) {
            throw new IllegalArgumentException("ledger.tests.ingest.budget-bytes must be positive");
        }
    }

    /** The defaults, for a context that binds no settings. */
    public static TestIngestProperties defaults() {
        return new TestIngestProperties(DataSize.ofGigabytes(2), Duration.ofDays(30), Duration.ofHours(24), 10_000);
    }
}
