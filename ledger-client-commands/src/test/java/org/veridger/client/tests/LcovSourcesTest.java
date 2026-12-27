// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testformat.CoverageReports;

/** The source files of lcov reports: one file has one name, however a report writes it. */
@VeridgerKind("UNIT")
class LcovSourcesTest {

    @TempDir
    Path tmp;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEW-g4-2")
    @Test
    @DisplayName("a source file that reports name relative and absolute, with and without \".\" and \"..\" steps, is one file, "
            + "found on this computer or not")
    void aFileNamedInDifferentWaysIsOneFile() throws IOException {
        Path source = Files.createDirectory(tmp.resolve("src")).resolve("a.js");
        Files.writeString(source, "a();\n", StandardCharsets.UTF_8);
        Path report = tmp.resolve("coverage").resolve("lcov.info");
        // as the reader of lcov hands a name on: with "/"
        String root = tmp.toString().replace('\\', '/');
        CoverageReports measured = new CoverageReports();

        for (String name : List.of("src/a.js", "./src/a.js", root + "/src/a.js", root + "/coverage/../src/./a.js")) {
            add(measured, report, name);
        }
        assertThat(measured.files()).isEqualTo(1);

        add(measured, report, "gone/b.js");
        add(measured, report, "gone/./b.js");
        assertThat(measured.files()).isEqualTo(2);
    }

    private static void add(CoverageReports measured, Path report, String name) throws IOException {
        String record = "SF:" + name + "\nDA:1,1\nend_of_record\n";
        measured.add(new ByteArrayInputStream(record.getBytes(StandardCharsets.UTF_8)), named -> LcovSources.placed(report, named));
    }
}
