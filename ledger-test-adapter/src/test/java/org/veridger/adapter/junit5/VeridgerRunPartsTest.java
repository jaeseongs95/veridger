// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.DirectoryLinks;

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

        assertThatIOException().isThrownBy(() -> VeridgerRunParts.join(parts.toString(), output, "tool"))
                .withMessageContaining("1 test JVM(s) did not finish");
        assertThat(results).doesNotExist();

        Files.delete(unfinished);
        VeridgerRunParts.join(parts.toString(), output, "tool");
        assertThat(Files.readString(results)).contains("SHOP-TC-UNIT-0001", "SHOP-TC-UNIT-0002");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7976")
    @Test
    @DisplayName("a folder of parts that is a link, stands below one or is on another host is not read, and the file of the run "
            + "before is gone")
    void aFolderOfPartsBehindALinkIsRefused() throws IOException {
        Path real = Files.createDirectories(parts.resolve("real/sub")).getParent();
        for (Path folder : List.of(real, real.resolve("sub"))) {
            ManifestFiles.write(folder.resolve("jvm-1" + VeridgerRunParts.RESULTS),
                    "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"SHOP-TC-UNIT-0001\",\"outcome\":\"PASS\"}\n");
        }
        Path link = parts.resolve("link");
        DirectoryLinks.createDirectoryLink(link, real);
        Path results = parts.resolve("results.ndjson");
        var output = new VeridgerRunParts.Output("results", VeridgerRunParts.RESULTS, results.toString());

        for (Map.Entry<String, String> refused : Map.of(link.toString(), "refusing to traverse symlink",
                link + "/sub", "refusing to traverse symlink", "//host.invalid/share/parts", "UNC and device paths").entrySet()) {
            Files.writeString(results, "of the run before");
            assertThatIOException().as(refused.getKey()).isThrownBy(() -> VeridgerRunParts.join(refused.getKey(), output, "tool"))
                    .withMessageContaining(refused.getValue());
            assertThat(results).doesNotExist();
        }
    }
}
