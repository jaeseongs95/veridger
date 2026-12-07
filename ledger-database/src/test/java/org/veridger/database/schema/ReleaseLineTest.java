// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.database.repository.SchemaHistoryRepository.Outcome;
import org.veridger.database.repository.SchemaHistoryRepository.Row;
import org.veridger.domain.value.Sha256;

/** RLM-11: what counts as the mark of the release line, for the gate of a later release that reads it. */
class ReleaseLineTest {

    private static final Instant T0 = Instant.parse("2026-12-07T09:00:00Z");
    private static final Sha256 DIGEST = Sha256.ofText("V35");

    @Test
    @DisplayName("RLM-11: only a SUCCEEDED row of V35 with the script release-line:14.2.2 is the mark; a FAILED one, one of another version, an attempt of the V35 file and an empty history are not")
    void onlyASucceededRowOfTheLastVersionWithTheScriptIsTheMark() {
        assertThat(ReleaseLine.SCRIPT).isEqualTo("release-line:14.2.2");
        assertThat(ReleaseLine.isMarked(List.of(new Row(35, 2, ReleaseLine.SCRIPT, DIGEST, T0, Outcome.SUCCEEDED)))).isTrue();
        assertThat(ReleaseLine.isMarked(List.of(new Row(35, 2, ReleaseLine.SCRIPT, DIGEST, T0, Outcome.FAILED)))).isFalse();
        assertThat(ReleaseLine.isMarked(List.of(new Row(34, 2, ReleaseLine.SCRIPT, DIGEST, T0, Outcome.SUCCEEDED)))).isFalse();
        assertThat(ReleaseLine.isMarked(List.of(new Row(35, 1, "V35__oauth_server.sql", DIGEST, T0, Outcome.SUCCEEDED))))
                .isFalse();
        assertThat(ReleaseLine.isMarked(List.of())).isFalse();
    }
}
