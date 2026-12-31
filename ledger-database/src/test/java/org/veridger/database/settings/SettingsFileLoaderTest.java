// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.ResourceBundle;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.FileSystemResource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class SettingsFileLoaderTest {

    @TempDir
    private Path folder;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8727")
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

        assertThat(refused.file()).isEqualTo(file.toAbsolutePath().toString());
        assertThat(refused.problem()).isEqualTo(problem);
        assertThat(refused.line()).isEqualTo(line);
        StringWriter trace = new StringWriter();
        refused.printStackTrace(new PrintWriter(trace));
        assertThat(trace.toString()).doesNotContain("Sup3rSecret");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8760")
    @ParameterizedTest
    @CsvSource(delimiter = ';', textBlock = """
            local.properties ; a=1\\nkey=Sup3rSecret\\uZZZZ\\n
            local.xml        ; <?xml version="1.0"?><!DOCTYPE properties SYSTEM \
            "http://java.sun.com/dtd/properties.dtd"><properties><entry key="a">&Sup3rSecret;</entry></properties>
            """)
    @DisplayName("a .properties or XML file that cannot be read is named, and nothing of its text")
    void theRefusalOfAPropertiesFileShowsNothing(String name, String content) throws IOException {
        Path file = Files.writeString(folder.resolve(name), content.replace("\\n", "\n"));

        UnreadableSettingsException refused = catchThrowableOfType(UnreadableSettingsException.class,
                () -> new SettingsPropertiesFileLoader().load(name, new FileSystemResource(file), null));

        assertThat(refused.file()).isEqualTo(file.toAbsolutePath().toString());
        assertThat(refused.problem()).isEqualTo(UnreadableSettingsException.Problem.SYNTAX);
        StringWriter trace = new StringWriter();
        refused.printStackTrace(new PrintWriter(trace));
        assertThat(trace.toString()).doesNotContain("Sup3rSecret");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWRB05")
    @ParameterizedTest
    @ValueSource(strings = {"en", "ko"})
    @DisplayName("the words for a syntax problem name no format: .properties and XML files have it too")
    void theSyntaxProblemNamesNoFormat(String language) {
        assertThat(ResourceBundle.getBundle("messages/settings-file", Locale.of(language),
                ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES))
                .getString("settings.file.problem." + UnreadableSettingsException.Problem.SYNTAX))
                .doesNotContain("YAML");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8728")
    @Test
    @DisplayName("a settings file that is not UTF-8 is refused as such")
    void aFileThatIsNotUtf8IsRefused() throws IOException {
        Path file = Files.write(folder.resolve("local.yaml"), "key: 값".getBytes("EUC-KR"));

        UnreadableSettingsException refused = catchThrowableOfType(UnreadableSettingsException.class,
                () -> new SettingsFileLoader().load("local.yaml", new FileSystemResource(file)));

        assertThat(refused.problem()).isEqualTo(UnreadableSettingsException.Problem.ENCODING);
    }
}
