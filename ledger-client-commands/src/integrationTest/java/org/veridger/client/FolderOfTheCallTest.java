// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.support.CliExtension;
import org.veridger.client.support.CliExtension.Cli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.ProgramStart;
import org.veridger.commandline.testing.RecordingOutput;

@VeridgerKind("INT")
@ExtendWith(CliExtension.class)
class FolderOfTheCallTest {

    @TempDir
    Path folder;

    private void write(String name, String text) throws Exception {
        Files.writeString(folder.resolve(name), text, StandardCharsets.UTF_8);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10185")
    @ParameterizedTest
    @ValueSource(strings = {"attachments-prepare data.bin", "attachments-upload plan --operation-key=k --file-list=list.txt",
            "tests-convert junit.xml --out=out.ndjson", "tests-convert *.xml --out=out.ndjson", "tests-scan . --out=out.ndjson",
            "tests-scan CartTest.java --root=. --out=out.ndjson", "tests-upload plan junit.xml --out=out.ndjson",
            "tests-sync plan manifest.ndjson"})
    @DisplayName("a relative path of the command line starts in the folder of the call")
    void aRelativePathStartsInTheFolderOfTheCall(String line, Cli cli) throws Exception {
        write("data.bin", "data");
        write("list.txt", "data.bin\n");
        write("junit.xml", """
                <testsuite name="t"><testcase name="a" classname="T"><properties>
                <property name="veridger.case_id" value="SHOP-TC-UNIT-0001"/></properties></testcase></testsuite>
                """);
        write("CartTest.java", "@VeridgerKind(\"UNIT\") class CartTest { @VeridgerCase(\"SHOP-TC-UNIT-0001\") @Test void a() {} }\n");
        write("manifest.ndjson", """
                {"format_version":3,"kind":"header","tool":"junit5","suite":"junit5"}
                {"format_version":3,"kind":"test","name":"CartTest.a()","case_kind":"UNIT","case_ids":["SHOP-TC-UNIT-0001"],\
                "framework":"junit5","source_file":"CartTest.java"}
                """);
        RecordingOutput output = new RecordingOutput();

        Outcome outcome = cli.withBeans(ProgramStart.folder(folder)).run(folder.resolve("secrets"), output, line.split(" "));

        assertThat(outcome.failure()).isNull();
        assertThat(output.info()).isNotBlank();
        assertThat(Files.exists(folder.resolve("out.ndjson"))).isEqualTo(List.of(line.split(" ")).contains("--out=out.ndjson"));
    }
}
