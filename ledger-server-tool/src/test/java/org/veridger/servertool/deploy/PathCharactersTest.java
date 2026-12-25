// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.UsageException;
import org.veridger.servertool.ServerErrorCode;
import org.w3c.dom.Document;

/**
 * (e): the home of a Windows installation ({@code --home}) and the Java runtime ({@code --java}) may have parentheses
 * ({@code C:/Program Files (x86)/...}) and letters of any script (a folder of Korean letters), and nothing that a service
 * definition, a command line or a unit file would read as syntax. The allowed characters are listed (letters, marks and digits
 * of Unicode, {@code . _ + - ( )}, and a space in the Java path of Windows); every other character is refused before anything is
 * written, so no character needs an escape to be safe: {@code " ' % & | ^ $ ! ; < > `} and the white space other than a space
 * stay refused. The WinSW file is XML in UTF-8 and escapes what it writes, as a second line of defense.
 */
@VeridgerKind("UNIT")
class PathCharactersTest {

    private static final String KOREAN = "한글 폴더";

    private static Map<String, String> personalPc(String home, String java) {
        Map<String, String> values = new HashMap<>();
        values.put(DeployOptions.PLATFORM, "windows");
        values.put(DeployOptions.HOME, home);
        values.put(DeployOptions.JAVA, java);
        values.put(DeployOptions.JDBC_URL, "jdbc:postgresql://localhost:5432/ledger");
        values.put(DeployOptions.APP_ACCOUNT, "ledger_app");
        return values;
    }

    private static String file(List<RenderedFile> files, String path) {
        return files.stream().filter(f -> f.path().equals(path)).map(RenderedFile::content).findFirst().orElseThrow();
    }

    private static Document xml(String text) throws Exception {
        return DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder()
                .parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }

    static Stream<Arguments> acceptedWindowsPaths() {
        return Stream.of(
                Arguments.of("C:/ProgramData/veridger", "C:/Program Files (x86)/Java/jdk-25/bin/java.exe"),
                Arguments.of("C:/Users/홍길동/베리저", "C:/" + KOREAN + "/jdk-25/bin/java.exe"),
                Arguments.of("D:/Apps(2)/veridger", "C:/Program Files/Eclipse Adoptium/jdk-25.0.1+9 (LTS)/bin/java.exe"),
                Arguments.of("C:/café/über", "C:/jdk-été/bin/java.exe"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6317")
    @ParameterizedTest
    @MethodSource("acceptedWindowsPaths")
    @DisplayName("a Windows home and Java path with parentheses, letters outside ASCII and (Java only) spaces are accepted and rendered")
    void parenthesesAndNonAsciiLettersAreAccepted(String home, String java) throws Exception {
        Map<String, String> values = personalPc(home, java);

        DeployParameters parameters = DeployTestBeans.parameters(values);
        List<RenderedFile> files = DeployTestBeans.render(values);

        assertThat(DeployTestBeans.platforms().of(parameters.layout().platform()).refusedOptions(parameters)).isEmpty();
        Document configuration = xml(file(files, home + "/lib/veridger.xml"));
        assertThat(configuration.getElementsByTagName("executable").item(0).getTextContent())
                .isEqualTo(java.replace('/', '\\'));
        assertThat(configuration.getElementsByTagName("logpath").item(0).getTextContent())
                .isEqualTo(home.replace('/', '\\') + "\\logs");
        assertThat(configuration.getElementsByTagName("arguments").item(0).getTextContent())
                .contains("-jar " + home + "/lib/ledger-mcp-server.jar --spring.config.import=file:" + home + "/etc/application.yaml,");
        assertThat(file(files, home + "/etc/application.yaml")).contains("directory: '" + home + "/data/attachments'");
    }

    static Stream<String> refusedCharacters() {
        return Stream.of("\"", "'", "%", "&", "|", "^", "$", "!", ";", "<", ">", "`", "\n", "\t", "{", "}", "[", "]", "*", "?",
                "#", "=", ",", "\\", "\u202e", "\u200b");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6318")
    @ParameterizedTest
    @MethodSource("refusedCharacters")
    @DisplayName("every character that a service definition, a command line or a unit would read as syntax stays refused in the Windows home and in the Java path")
    void syntaxCharactersAreRefused(String character) {
        for (String option : List.of(DeployOptions.HOME, DeployOptions.JAVA)) {
            String bad = DeployOptions.HOME.equals(option) ? "C:/Apps/a" + character + "b" : "C:/Java/a" + character + "b/bin/java.exe";
            Map<String, String> values = personalPc("C:/ProgramData/veridger", "C:/Java/jdk-25/bin/java.exe");
            values.put(option, bad);

            assertThatThrownBy(() -> DeployTestBeans.parameters(values)).as(option + " " + bad.length())
                    .isInstanceOfSatisfying(UsageException.class, e -> {
                        assertThat(e.code()).isEqualTo(ServerErrorCode.INVALID_DEPLOY_VALUE);
                        assertThat(e.arguments()).containsExactly(option);
                    });
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6319")
    @ParameterizedTest
    @ValueSource(strings = { "C:/Apps/a b", "C:/Apps/x/../y", "C:/Apps/./y", "relative/path", "/opt/x", "C:" })
    @DisplayName("the home has no space and no dot segment, and is a drive path")
    void theHomeStaysPlain(String home) {
        Map<String, String> values = personalPc(home, "C:/Java/jdk-25/bin/java.exe");

        assertThatThrownBy(() -> DeployTestBeans.parameters(values)).isInstanceOfSatisfying(UsageException.class,
                e -> assertThat(e.arguments()).containsExactly(DeployOptions.HOME));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6320")
    @Test
    @DisplayName("a Linux Java path may have parentheses and letters outside ASCII too, and the unit file holds them unchanged; a space or a systemd specifier is still refused")
    void linuxPaths() {
        Map<String, String> values = new HashMap<>();
        values.put(DeployOptions.JAVA, "/opt/자바 (25)".replace(' ', '-') + "/bin/java");
        values.put(DeployOptions.JDBC_URL, "jdbc:postgresql://db.example.org:5432/ledger");
        values.put(DeployOptions.APP_ACCOUNT, "ledger_app");

        List<RenderedFile> files = DeployTestBeans.render(values);

        assertThat(file(files, "/etc/systemd/system/veridger.service"))
                .contains("ExecStart=/opt/자바-(25)/bin/java -Duser.timezone=UTC");
        for (String bad : List.of("/opt/java 25/bin/java", "/opt/%h/java", "/opt/$HOME/java", "/opt/a\"b/java", "/opt/a;b/java")) {
            Map<String, String> refused = new HashMap<>(values);
            refused.put(DeployOptions.JAVA, bad);
            assertThatThrownBy(() -> DeployTestBeans.parameters(refused)).as(bad)
                    .isInstanceOfSatisfying(UsageException.class,
                            e -> assertThat(e.arguments()).containsExactly(DeployOptions.JAVA));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6321")
    @Test
    @DisplayName("the WinSW file escapes the characters of XML in what it writes (second line of defence: such a value does not pass the check)")
    void winswEscapesXml() throws Exception {
        DeployLayout layout = DeployLayout.windows("veridger", "C:/ProgramData/veridger");
        DeployParameters parameters = new DeployParameters(layout, "C:/a&b <c>\"d'/java.exe",
                "jdbc:postgresql://127.0.0.1:5432/ledger", "ledger_app", "ledger", 8864, 8865, null, null);

        String configuration = WinswServices.configuration(parameters, Service.mcp(layout));

        Document document = xml(configuration);
        assertThat(document.getElementsByTagName("executable").item(0).getTextContent())
                .isEqualTo("C:\\a&b <c>\"d'\\java.exe");
        assertThat(configuration).contains("<executable>C:\\a&amp;b &lt;c&gt;&quot;d&apos;\\java.exe</executable>");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7416")
    @Test
    @DisplayName("a character that XML cannot hold never gets into the WinSW file")
    void winswRefusesWhatXmlCannotHold() {
        DeployLayout layout = DeployLayout.windows("veridger", "C:/ProgramData/veridger");
        for (String java : List.of("C:/a\u0001b/java.exe", "C:/a\uD83D/java.exe")) {
            DeployParameters parameters = new DeployParameters(layout, java, "jdbc:postgresql://127.0.0.1:5432/ledger",
                    "ledger_app", "ledger", 8864, 8865, null, null);

            assertThatThrownBy(() -> WinswServices.configuration(parameters, Service.mcp(layout)))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("control character");
        }
    }
}
