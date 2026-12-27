// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * The limits of the bulk upload of test results ({@code ledger.tests.ingest.*}). Its budget is its own and never counts against
 * the budget of the attachments.
 *
 * @param budgetBytes        the declared bytes of all uploaded test files whose bytes are kept, together (default 2GB)
 * @param retention          how long the bytes of a file are kept after it was read or refused (default 30 days); its row, SHA-256
 *                           and parser version are kept for good
 * @param abandonAfter       how long a run whose file was not published may stay open (default 24 hours): then the run is
 *                           ABANDONED and its bytes are deleted
 * @param stagedPerProject   how many files of one project may be staged at once (default 1)
 * @param stagedPerAuthor    how many files of one author may be staged at once, in all projects (default 4)
 * @param shardRows          how many results are written in one transaction while a file is read (default 10000)
 */
@ConfigurationProperties(prefix = "ledger.tests.ingest")
public record TestIngestProperties(@DefaultValue("2GB") DataSize budgetBytes, @DefaultValue("30d") Duration retention,
        @DefaultValue("24h") Duration abandonAfter, @DefaultValue("1") int stagedPerProject,
        @DefaultValue("4") int stagedPerAuthor, @DefaultValue("10000") int shardRows) {

    public TestIngestProperties {
        if (budgetBytes.toBytes() < 1 || retention.isNegative() || !abandonAfter.isPositive() || stagedPerProject < 1
                || stagedPerAuthor < 1 || shardRows < 1 || shardRows > 100_000) {
            throw new IllegalArgumentException("ledger.tests.ingest: retention may not be negative, every other limit must be positive, "
                    + "and shard-rows is at most 100000");
        }
    }

    /** The defaults, for a context that binds no settings. */
    public static TestIngestProperties defaults() {
        return new TestIngestProperties(DataSize.ofGigabytes(2), Duration.ofDays(30), Duration.ofHours(24), 1, 4, 10_000);
    }
}
