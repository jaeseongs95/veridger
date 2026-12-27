// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * Guards the six thin {@code deploy/} bootstrap scripts: forbids embedded scripting engines and internal tracking IDs,
 * verifies trust-boundary checks and Java handoff targets, and keeps
 * {@code .github/workflows/release-publish.yml} key-pinning and version-sync checks aligned.
 */
@VeridgerKind("UNIT")
class DeployScriptGuardTest {

    private static final List<Pattern> FORBIDDEN_ENGINES = List.of(
            Pattern.compile("powershell", Pattern.CASE_INSENSITIVE),
            Pattern.compile("pwsh", Pattern.CASE_INSENSITIVE),
            Pattern.compile("add-type", Pattern.CASE_INSENSITIVE),
            Pattern.compile("scriptblock", Pattern.CASE_INSENSITIVE),
            Pattern.compile("invoke-expression", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\biex\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("-encodedcommand", Pattern.CASE_INSENSITIVE),
            Pattern.compile("-executionpolicy", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bpython3?\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\beval\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("csc\\.exe", Pattern.CASE_INSENSITIVE));

    private static final List<Pattern> INTERNAL_IDS = List.of(
            Pattern.compile("PG_" + "LEDGER_MCP"),
            Pattern.compile("\\b[IDSTC]-[0-9]{4}\\b"),
            Pattern.compile("\\bADR-[0-9]{4}\\b"),
            Pattern.compile("\\bTC-[A-Z0-9_]+-[0-9]{4,}\\b"),
            Pattern.compile("\\bWave [0-9]+\\b"),
            Pattern.compile("\\bSEC-[0-9]+\\b"));

    /** The lines of a Windows script that refuse an argument which the command interpreter would not keep as text. */
    private static final String ARGUMENTS = "refusal of special characters";

    private static final Pattern COMMENT = Pattern.compile("\\s*(?:#|::|@?rem(?:\\s|$))", Pattern.CASE_INSENSITIVE);

    private static final Pattern SH_PINNED_KEY = Pattern.compile(
            "(?m)^RELEASE_SIGNING_KEY='(ssh-ed25519 [A-Za-z0-9+/=]+ veridger-release-signing)'$");
    private static final Pattern PRODUCT_VERSION = Pattern.compile("(?m)^version=(\\S+)$");
    private static final Pattern SH_VERSION = Pattern.compile("(?m)^VERSION=(v[0-9]+\\.[0-9]+\\.[0-9]+)$");
    private static final Pattern INSTALL_CMD_VERSION = Pattern.compile(
            "(?m)^if \"%VI_VER%\"==\"\" set \"VI_VER=(v[0-9]+\\.[0-9]+\\.[0-9]+)\"$");
    private static final Pattern HOOK_CMD_VERSION = Pattern.compile(
            "(?m)^set \"VH_VER=(v[0-9]+\\.[0-9]+\\.[0-9]+)\"");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7140")
    @ParameterizedTest
    @ValueSource(strings = {
        "deploy/install.sh",
        "deploy/install.cmd",
        "deploy/veridger-updater.sh",
        "deploy/veridger-updater.cmd",
        "deploy/install-hook.sh",
        "deploy/install-hook.cmd"
    })
    @DisplayName("thin deploy scripts contain zero embedded scripting engines or bypass flags")
    void scriptsForbidEmbeddedScriptingEngines(String script) {
        String text = Repository.read(script);
        for (Pattern pattern : FORBIDDEN_ENGINES) {
            assertThat(pattern.matcher(text).find())
                    .as("%s must not match forbidden pattern %s", script, pattern.pattern())
                    .isFalse();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7141")
    @ParameterizedTest
    @ValueSource(strings = {
        "deploy/install.sh",
        "deploy/install.cmd",
        "deploy/veridger-updater.sh",
        "deploy/veridger-updater.cmd",
        "deploy/install-hook.sh",
        "deploy/install-hook.cmd"
    })
    @DisplayName("thin deploy scripts contain zero internal tracking IDs")
    void scriptsContainNoInternalTrackingIds(String script) {
        String text = Repository.read(script);
        for (Pattern pattern : INTERNAL_IDS) {
            assertThat(pattern.matcher(text).find())
                    .as("%s must not match internal ID pattern %s", script, pattern.pattern())
                    .isFalse();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7143")
    @Test
    @DisplayName("each thin deploy script invokes its target Java command and keeps trust-boundary checks")
    void scriptsInvokeTargetCommandsAndKeepTrustBoundaryChecks() {
        assertThat(commandLines("deploy/install.sh"))
                .contains("/ledger-server-tool.jar\n", "-jar \"$program\" install ", "-Y verify ", "\"$RELEASE_SIGNING_KEY\" >",
                        "sha256sum <", "umask 077", "[ ! -L ");
        assertThat(commandLines("deploy/install.cmd"))
                .contains("\"VI_PROGRAM=ledger-server-tool.jar\"", "\\%VI_PROGRAM%\" %VI_CMD_ARGS%", "-Y verify ", "%RELEASE_SIGNING_KEY%>",
                        "\"%VI_CERTUTIL%\" -hashfile ", "\"%VI_ICACLS%\" ", "%%~aI");

        // The updaters leave the signature to ledger-server-tool.jar: what they check themselves are the options and the paths.
        assertThat(commandLines("deploy/veridger-updater.sh"))
                .contains("/ledger-server-tool.jar\n", "-jar \"$PROGRAM\" host-update apply ", "umask 077", "[ ! -L ");
        assertThat(commandLines("deploy/veridger-updater.cmd"))
                .contains("\"VU_PROGRAM=ledger-server-tool.jar\"", "\\%VU_PROGRAM%\" host-update apply ", "\"%VU_ICACLS%\" ", "%%~aI");

        assertThat(commandLines("deploy/install-hook.sh"))
                .contains("/ledger-hook-resident.jar\" ", "set -- install-hook ", "-Y verify ", "\"$RELEASE_SIGNING_KEY\" >",
                        "sha256sum <", "umask 077", "[ ! -L ");
        assertThat(commandLines("deploy/install-hook.cmd"))
                .contains("\\ledger-hook-resident.jar\" %VH_CMD_ARGS%", "-Y verify ", "%RELEASE_SIGNING_KEY%>",
                        "\"%VH_CERTUTIL%\" -hashfile ", "\"%VH_ICACLS%\" ", "%%~aI");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEW-d12-7")
    @Test
    @DisplayName("the usage line of install.cmd names --download, which the script takes")
    void theUsageOfInstallCmdNamesDownload() {
        String script = Repository.read("deploy/install.cmd");
        assertThat(script).contains("if \"%VI_ARG%\"==\"--download\" goto :download");
        assertThat(script.lines().filter(line -> line.startsWith("echo Usage: "))).singleElement().asString()
                .contains("[--download [vX.Y.Z^|latest]]");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7144")
    @ParameterizedTest
    @ValueSource(strings = {"deploy/install.cmd", "deploy/veridger-updater.cmd", "deploy/install-hook.cmd"})
    @DisplayName("no Windows script compares an exit code with \"errorlevel\", which takes a negative code for a success")
    void windowsScriptsTakeEveryOtherCodeForAFailure(String script) {
        assertThat(commandLines(script)).doesNotContainPattern("(?i)\\bif\\s+(?:not\\s+)?errorlevel\\b");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7145")
    @Test
    @DisplayName("all six deploy scripts agree with release-publish.yml on the pinned signing key and the version markers, and name the version of the build")
    void scriptsMatchReleasePublishWorkflow() {
        String workflow = Repository.read(".github/workflows/release-publish.yml");
        assertThat(workflow)
                .contains("RELEASE_SIGNING_KEY='$pinned'")
                .contains("set \\\"RELEASE_SIGNING_KEY=$pinned\\\"")
                .contains("VERSION=$TAG")
                .contains("if \\\"%VI_VER%\\\"==\\\"\\\" set \\\"VI_VER=$TAG\\\"")
                .contains("set \\\"VH_VER=$TAG\\\"");

        Matcher keyMatcher = SH_PINNED_KEY.matcher(Repository.read("deploy/install.sh"));
        assertThat(keyMatcher.find()).as("pinned key in deploy/install.sh").isTrue();
        String pinned = keyMatcher.group(1);

        for (String shScript : List.of("deploy/install-hook.sh", "deploy/veridger-updater.sh")) {
            assertThat(Repository.read(shScript))
                    .as("pinned key in %s", shScript)
                    .contains("RELEASE_SIGNING_KEY='" + pinned + "'");
        }
        for (String cmdScript : List.of(
                "deploy/install.cmd", "deploy/install-hook.cmd", "deploy/veridger-updater.cmd")) {
            assertThat(Repository.read(cmdScript))
                    .as("pinned key in %s", cmdScript)
                    .contains("set \"RELEASE_SIGNING_KEY=" + pinned + "\"");
        }

        Matcher installShVer = SH_VERSION.matcher(Repository.read("deploy/install.sh"));
        Matcher hookShVer = SH_VERSION.matcher(Repository.read("deploy/install-hook.sh"));
        Matcher installCmdVer = INSTALL_CMD_VERSION.matcher(Repository.read("deploy/install.cmd"));
        Matcher hookCmdVer = HOOK_CMD_VERSION.matcher(Repository.read("deploy/install-hook.cmd"));
        assertThat(installShVer.find()).isTrue();
        assertThat(hookShVer.find()).isTrue();
        assertThat(installCmdVer.find()).isTrue();
        assertThat(hookCmdVer.find()).isTrue();
        String tag = installShVer.group(1);
        Matcher product = PRODUCT_VERSION.matcher(Repository.read("gradle.properties"));
        assertThat(product.find()).as("version in gradle.properties").isTrue();
        assertThat(tag).isEqualTo("v" + product.group(1));
        assertThat(hookShVer.group(1)).isEqualTo(tag);
        assertThat(installCmdVer.group(1)).isEqualTo(tag);
        assertThat(hookCmdVer.group(1)).isEqualTo(tag);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7146")
    @Test
    @DisplayName("a comment is no command line, however a batch file or a shell script writes it")
    void commentsAreNoCommandLines() {
        assertThat(withoutComments("""
                rem a
                  rem b
                REM c
                @rem d
                :: e
                  # f
                rem
                echo remark
                :label
                """)).isEqualTo("echo remark\n:label");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7147")
    @Test
    @DisplayName("the Windows checks say that their runner is thrown away, so the tests of the Windows scripts run with its administrator rights and cannot be skipped")
    void theWindowsChecksRunTheTestsOfTheScripts() {
        String workflow = Repository.read(".github/workflows/repository-checks.yml");
        assertThat(workflow.substring(workflow.indexOf("\n  windows-group:"), workflow.indexOf("\n  licenses:")))
                .contains("tasks: \":ledger-client-commands:processTest :ledger-server-tool:processTest :ledger-cli:processTest\"", "\n          VERIDGER_DISPOSABLE_HOST: \"true\"\n");
        assertThat(Repository.read("ledger-server-tool/src/processTest/java/org/veridger/servertool/deploy/DeployScriptSandbox.java"))
                .contains("DISPOSABLE_HOST = \"VERIDGER_DISPOSABLE_HOST\"", "\"true\".equals(System.getenv(DISPOSABLE_HOST))");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7900")
    @ParameterizedTest
    @MethodSource("sharedFunctions")
    @DisplayName("a function that several deploy scripts carry has the same text in each, so what the tests of one script show holds for all")
    void sharedFunctionsHaveTheSameText(String function, List<String> scripts) {
        Map<String, String> texts = new TreeMap<>();
        for (String script : scripts) {
            texts.put(script, function(script, function));
        }
        assertThat(texts.values()).as("%s in %s", function, texts).doesNotContain("").containsOnly(texts.values().iterator().next());
    }

    static Stream<Arguments> sharedFunctions() {
        List<String> windows = List.of("deploy/install.cmd", "deploy/install-hook.cmd");
        List<String> posix = List.of("deploy/install.sh", "deploy/install-hook.sh");
        return Stream.of(
                Stream.of("make_stage", "protect_stage", "fetch", "verify_sig_and_tag", "read_manifest", "manifest_entry",
                        "malformed_line", "check_path", "link_loop", "check_value", "check_repo", "check_tag", "is_sha256")
                        .map(function -> Arguments.of(function, windows)),
                Stream.of(ARGUMENTS, "option", "missing")
                        .map(function -> Arguments.of(function, List.of("deploy/install.cmd", "deploy/install-hook.cmd",
                                "deploy/veridger-updater.cmd"))),
                Stream.of("is_release_tag", "compute_sha256", "sums_entry", "verify_sha256_entry", "verify_release_version",
                        "check_no_symlink_ancestors", "copy_regular_no_link", "fetch").map(function -> Arguments.of(function, posix)),
                Stream.of(Arguments.of("is_repo", List.of("deploy/install.sh", "deploy/install-hook.sh",
                        "deploy/veridger-updater.sh")))).flatMap(functions -> functions);
    }

    /** The text of a function without what names the script itself: its file, its variables and its private folder. */
    private static String function(String script, String name) {
        String text = Repository.read(script).replace("\r\n", "\n");
        return functionPattern(script, name).matcher(text).results().map(MatchResult::group).collect(Collectors.joining()).strip()
                .replaceAll("\\bV[IHU]_", "V_")
                .replaceAll("\\b(?:install|install-hook|veridger-updater)\\.(?:cmd|sh)\\b", "script")
                .replaceAll("veridger-[a-z-]+-%RANDOM%", "veridger-%RANDOM%");
    }

    /** A function of a script from the line of its name to its end; the arguments are read by lines that have no name of their own. */
    private static Pattern functionPattern(String script, String name) {
        if (name.equals(ARGUMENTS)) {
            return Pattern.compile("(?ms)^set \"PROMPT=A\"$.*? goto :refused\n(?=\n)");
        }
        String opening = script.endsWith(".cmd") ? ":" + name : name + "\\(\\) \\{";
        String end = script.endsWith(".cmd") ? "(?=^:|\\z)" : "^}$";
        return Pattern.compile("(?ms)^" + opening + "$.*?" + end);
    }

    /** The text of a script without its comments: a check that only a comment names is not made. */
    private static String commandLines(String script) {
        return withoutComments(Repository.read(script));
    }

    private static String withoutComments(String text) {
        return text.lines().filter(line -> !COMMENT.matcher(line).lookingAt()).collect(Collectors.joining("\n"));
    }
}
