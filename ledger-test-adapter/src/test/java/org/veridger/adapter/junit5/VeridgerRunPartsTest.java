// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@VeridgerKind("UNIT")
class VeridgerRunPartsTest {

    @TempDir
    Path parts;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7848")
    @Test
    @DisplayName("while one JVM of a run has not finished its files nothing is joined and the file of the run before is gone; the "
            + "results are joined once every JVM has")
    void aRunWithAnUnfinishedJvmGivesNoFile() throws IOException {
        for (int jvm = 1; jvm <= 2; jvm++) {
            ManifestFiles.write(parts.resolve("jvm-" + jvm + VeridgerRunParts.RESULTS),
                    "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"SHOP-TC-UNIT-000" + jvm + "\",\"outcome\":\"PASS\"}\n");
        }
        Path unfinished = Files.createFile(parts.resolve("jvm-3" + VeridgerRunParts.UNFINISHED));
        Path results = Files.writeString(parts.resolve("results.ndjson"), "of the run before");
        var output = new VeridgerRunParts.Output("results", VeridgerRunParts.RESULTS, results.toString());

        assertThatIOException().isThrownBy(() -> VeridgerRunParts.join(parts, output, "tool"))
                .withMessageContaining("1 test JVM(s) did not finish");
        assertThat(results).doesNotExist();

        Files.delete(unfinished);
        VeridgerRunParts.join(parts, output, "tool");
        assertThat(Files.readString(results)).contains("SHOP-TC-UNIT-0001", "SHOP-TC-UNIT-0002");
    }
}
