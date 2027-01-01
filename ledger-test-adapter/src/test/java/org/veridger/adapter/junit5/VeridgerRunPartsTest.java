// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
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

        assertThatIOException().isThrownBy(() -> VeridgerRunParts.join(List.of(parts), null, results, "tool"))
                .withMessageContaining("1 test JVM(s) did not finish");
        assertThat(results).doesNotExist();

        Files.delete(unfinished);
        VeridgerRunParts.join(List.of(parts), null, results, "tool");
        assertThat(Files.readString(results)).contains("SHOP-TC-UNIT-0001", "SHOP-TC-UNIT-0002");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8619")
    @Test
    @DisplayName("when a joined file cannot be written the failure keeps what stopped it as its cause, and that of a second file "
            + "as a suppressed failure")
    void theFailureOfAJoinKeepsItsCauses() throws IOException {
        for (String ending : List.of(VeridgerRunParts.MANIFEST, VeridgerRunParts.RESULTS)) {
            Files.writeString(parts.resolve("jvm-1" + ending), "{\"kind\":\"result\"}\n");
        }

        assertThatIOException()
                .isThrownBy(() -> VeridgerRunParts.join(List.of(parts), parts.resolve("manifest.ndjson"),
                        parts.resolve("results.ndjson"), "tool"))
                .satisfies(failure -> {
                    assertThat(failure).hasCauseInstanceOf(IllegalArgumentException.class);
                    assertThat(failure.getSuppressed()).singleElement()
                            .satisfies(second -> assertThat(second).hasCauseInstanceOf(IllegalArgumentException.class));
                });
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

        for (Map.Entry<String, String> refused : refusedFolders(link).entrySet()) {
            Files.writeString(results, "of the run before");
            assertThatIOException().as(refused.getKey())
                    .isThrownBy(() -> VeridgerRunParts.join(List.of(Path.of(refused.getKey())), null, results, "tool"))
                    .withMessageContaining(refused.getValue());
            assertThat(results).doesNotExist();
        }
    }

    /** The folders that are not read, each with what the refusal says of it. */
    private static Map<String, String> refusedFolders(Path link) {
        Map<String, String> folders = new LinkedHashMap<>();
        folders.put(link.toString(), "refusing to traverse symlink");
        folders.put(link + "/sub", "refusing to traverse symlink");
        // Where a path keeps no UNC root, "//host" is read as a local folder and there is nothing to refuse.
        String otherHost = Path.of("//host.invalid/share/parts").toString();
        if (otherHost.startsWith("//") || otherHost.startsWith("\\\\")) {
            folders.put(otherHost, "UNC and device paths");
        }
        return folders;
    }

    private static final String OLDER = "20260101T000000000Z-ffffffff";
    private static final String NEWER = "20260102T000000000Z-00000000";

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8447")
    @Test
    @DisplayName("of the files of several runs in several folders of parts, also in folders of the tasks below them, the newest "
            + "run is joined, and the folders of the others are told")
    void theNewestRunIsJoinedAndTheOthersAreLeftOut() throws IOException {
        Path first = Files.createDirectories(parts.resolve("first/test"));
        Path second = Files.createDirectories(parts.resolve("second"));
        Path stale = Files.createDirectories(parts.resolve("first/integrationTest"));
        result(first, NEWER + "~jvm-1", 1);
        result(second, NEWER + "~jvm-1", 2);
        result(stale, OLDER + "~jvm-1", 3);
        result(second, "jvm-2", 4);
        Path results = parts.resolve("results.ndjson");

        VeridgerRunParts.Joined joined = VeridgerRunParts.join(List.of(parts.resolve("first"), second), null, results, "tool");

        assertThat(joined.runId()).isEqualTo(NEWER);
        assertThat(joined.results()).isEqualTo(2);
        assertThat(joined.tests()).isZero();
        assertThat(joined.leftOut()).containsExactlyInAnyOrder(stale.toRealPath(), second.toRealPath());
        assertThat(Files.readString(results)).contains("SHOP-TC-UNIT-0001", "SHOP-TC-UNIT-0002")
                .doesNotContain("SHOP-TC-UNIT-0003", "SHOP-TC-UNIT-0004");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8448")
    @Test
    @DisplayName("an unfinished mark of the joined run refuses the join, and one of an older run alone does not")
    void onlyTheMarksOfTheJoinedRunCount() throws IOException {
        result(parts, NEWER + "~jvm-1", 1);
        Files.createFile(parts.resolve(OLDER + "~jvm-2" + VeridgerRunParts.UNFINISHED));
        Path results = parts.resolve("results.ndjson");

        assertThat(VeridgerRunParts.join(List.of(parts), null, results, "tool").results()).isEqualTo(1);

        Files.createFile(parts.resolve(NEWER + "~jvm-3" + VeridgerRunParts.UNFINISHED));
        assertThatIOException().isThrownBy(() -> VeridgerRunParts.join(List.of(parts), null, results, "tool"))
                .withMessageContaining("did not finish");
        assertThat(results).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWD12")
    @Test
    @DisplayName("a join with one output whose path is refused for its text fails with the reason and replaces the file of the run "
            + "before at the other output, whichever of the two it is")
    void anOutputWithAnUnusablePathDoesNotKeepTheOtherOne() throws IOException {
        ManifestFiles.write(parts.resolve("jvm-1" + VeridgerRunParts.MANIFEST),
                "{\"format_version\":3,\"kind\":\"test\",\"name\":\"of this run\",\"case_kind\":\"UNIT\"}\n");
        result(parts, "jvm-1", 1);
        // a device name of Windows, which the adapter refuses on every system
        Path unusable = parts.resolve("NUL.ndjson");

        Path results = Files.writeString(parts.resolve("results.ndjson"), "of the run before");
        assertThatIOException().isThrownBy(() -> VeridgerRunParts.join(List.of(parts), unusable, results, "tool"))
                .withMessageContaining("reserved device name");
        assertThat(Files.readString(results)).contains("SHOP-TC-UNIT-0001").doesNotContain("of the run before");

        Path manifest = Files.writeString(parts.resolve("manifest.ndjson"), "of the run before");
        assertThatIOException().isThrownBy(() -> VeridgerRunParts.join(List.of(parts), manifest, unusable, "tool"))
                .withMessageContaining("reserved device name");
        assertThat(Files.readString(manifest)).contains("of this run").doesNotContain("of the run before");
    }

    /** Writes the part with the results of one JVM: one test case that passed, numbered {@code number}. */
    private static void result(Path folder, String jvm, int number) throws IOException {
        ManifestFiles.write(folder.resolve(jvm + VeridgerRunParts.RESULTS),
                "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"SHOP-TC-UNIT-000" + number
                        + "\",\"outcome\":\"PASS\"}\n");
    }
}
