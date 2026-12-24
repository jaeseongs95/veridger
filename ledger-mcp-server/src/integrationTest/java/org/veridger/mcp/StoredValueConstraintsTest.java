// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.mcp.support.McpServerTest;

/** The schema has no CHECK, so the constraints of what is stored have to run in the server. */
@VeridgerKind("INT")
@McpServerTest
class StoredValueConstraintsTest {

    @Autowired
    private TestRunRepository runs;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9667")
    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    @DisplayName("a wrong value is refused at the repository of the server before a statement runs")
    void aWrongValueIsRefused(int shardNo) {
        ValidationException refused = catchThrowableOfType(ValidationException.class,
                () -> runs.insertShard("no-run", shardNo, "a".repeat(64), 0, "user:owner", Instant.EPOCH));

        assertThat(refused.issues()).extracting(ValidationIssue::path).containsExactly("shard_no");
    }
}
