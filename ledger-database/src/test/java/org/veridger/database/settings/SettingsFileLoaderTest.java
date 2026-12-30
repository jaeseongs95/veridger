// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.io.FileSystemResource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class SettingsFileLoaderTest {

    @TempDir
    private Path folder;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWF02")
    @ParameterizedTest
    @CsvSource(delimiter = ';', textBlock = """
            a: 1\\nkey: [Sup3rSecret\\n                 ; SYNTAX        ; 3
            a: 1\\nkey: *Sup3rSecret\\n                 ; ANCHOR        ; 2
            a: 1\\nkey: !Sup3rSecret x\\n               ; VALUE         ; 2
            Sup3rSecret: 1\\nSup3rSecret: 2\\n           ; DUPLICATE_KEY ; 2
            a: 1\\nkey: !!int Sup3rSecret\\n            ; VALUE         ; 0
            """)
    @DisplayName("a YAML file that cannot be read is named with its line and the kind of the problem, and nothing of its text")
    void theRefusalNamesThePlaceAndShowsNothing(String content, UnreadableSettingsException.Problem problem, int line)
            throws IOException {
        Path file = Files.writeString(folder.resolve("local.yaml"), content.replace("\\n", "\n"));

        UnreadableSettingsException refused = catchThrowableOfType(UnreadableSettingsException.class,
                () -> new SettingsFileLoader().load("local.yaml", new FileSystemResource(file)));

        assertThat(refused.getFile()).isEqualTo(file.toAbsolutePath().toString());
        assertThat(refused.getProblem()).isEqualTo(problem);
        assertThat(refused.getLine()).isEqualTo(line);
        StringWriter trace = new StringWriter();
        refused.printStackTrace(new PrintWriter(trace));
        assertThat(trace.toString()).doesNotContain("Sup3rSecret");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWF03")
    @Test
    @DisplayName("a settings file that is not UTF-8 is refused as such")
    void aFileThatIsNotUtf8IsRefused() throws IOException {
        Path file = Files.write(folder.resolve("local.yaml"), "key: 값".getBytes("EUC-KR"));

        UnreadableSettingsException refused = catchThrowableOfType(UnreadableSettingsException.class,
                () -> new SettingsFileLoader().load("local.yaml", new FileSystemResource(file)));

        assertThat(refused.getProblem()).isEqualTo(UnreadableSettingsException.Problem.ENCODING);
    }
}
