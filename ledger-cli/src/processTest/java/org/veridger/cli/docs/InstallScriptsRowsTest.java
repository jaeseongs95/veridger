// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.InstallerSandbox;

/**
 * The rows of the installers that {@code InstallScriptsTest} does not state: the name of the instance, the order and the form of
 * the calls of Java, the {@code --stdin} contract, the words that PCS-004 removed, and the two lines of each installer that read
 * a default (on {@code install.sh}, run by a POSIX sh with a function for Java; on {@code install.cmd}, run
 * by the cmd.exe of Windows with a batch file for Java). The scripts are read as text, so most cases run everywhere.
 */
class InstallScriptsRowsTest {

    private static final String SH = "deploy/install.sh";
    private static final String CMD = "deploy/install.cmd";

    private static List<String> lines(String script) {
        return Repository.read(script).lines().toList();
    }

    private static List<String> shCode() {
        return lines(SH).stream().filter(line -> !line.isBlank() && !line.strip().startsWith("#")).toList();
    }

    private static List<String> cmdCode() {
        return lines(CMD).stream().filter(line -> !line.isBlank() && !line.strip().toLowerCase(Locale.ROOT).startsWith("rem ")
                && !"@echo off".equalsIgnoreCase(line.strip())).toList();
    }

    private static int first(List<String> code, String fragment) {
        for (int i = 0; i < code.size(); i++) {
            if (code.get(i).contains(fragment)) {
                return i;
            }
        }
        return -1;
    }

    private static List<String> containing(List<String> code, String fragment) {
        return code.stream().filter(line -> line.contains(fragment)).toList();
    }

    /** The lines of the routine :ask of install.cmd: its label up to the next label. */
    private static List<String> askRoutine(List<String> code) {
        int from = code.indexOf(":ask");
        assertThat(from).as(":ask").isNotNegative();
        int to = from + 1;
        while (to < code.size() && !code.get(to).startsWith(":")) {
            to++;
        }
        return code.subList(from, to);
    }

    // ---- INS-041 ------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("INS-041: install.sh takes --name= and passes it on as it is, install.cmd takes the name as its 8th argument; both compose the services, the user and the directories from it, none names a default instance in a path, and both run render-deploy --check before the first step on the operating system")
    void ins041_theNameIsPassedOnAndComposed() {
        List<String> sh = shCode();
        List<String> cmd = cmdCode();

        assertThat(sh).contains("    --name=*) NAME=${arg#*=}; set -- \"$@\" \"$arg\" ;;", "SVC=$NAME", "ADMIN=$NAME-admin",
                "LIB=/opt/$NAME", "ETC=/etc/$NAME");
        assertThat(cmd).contains("set \"NAME=%~8\"", "set \"SVC=%NAME%\" & set \"ADMIN=%NAME%-admin\"",
                "set \"WHOME=C:\\ProgramData\\%NAME%\" & set \"HOME=C:/ProgramData/%NAME%\"");
        // the check by Java comes before the first step that changes the host
        assertThat(first(sh, "render-deploy --check")).isNotNegative().isLessThan(first(sh, "systemctl stop"))
                .isLessThan(first(sh, "useradd")).isLessThan(first(sh, "prepare-host"));
        assertThat(first(cmd, "render-deploy --check")).isNotNegative().isLessThan(first(cmd, "\"%VI_SYS32%\\sc.exe\" query"))
                .isLessThan(first(cmd, "stop /stopwait")).isLessThan(first(cmd, "call :steps"));
        // no path or name of an instance is written into the code: the name is the option, the default comes from Java
        for (String line : List.of(String.join("\n", sh), String.join("\n", cmd))) {
            assertThat(line).doesNotContain("/opt/veridger", "/etc/veridger", "ProgramData\\veridger", "ProgramData/veridger",
                    "veridger-admin", "NAME=veridger", "set \"NAME=veridger\"");
        }
    }

    // ---- INS-046 (what holds), SET-050, SET-051, FUP-INS-01 --------------------------------------------------------

    @Test
    @DisplayName("INS-046: install.cmd runs its steps in the order check, stop, prepare-host, secrets, driver-register, setup, services, start, takes a secret only with --if-absent and copies a token only with --copy-to; install.sh puts a comment above the first useradd, runuser and systemctl of each run saying why Java cannot do it")
    void ins046_theOrderAndTheCommentsOfTheOperatingSystemSteps() {
        List<String> cmd = cmdCode();
        List<String> order = List.of("render-deploy --check", "stop /stopwait", ":steps", "prepare-host",
                "secret-set ledger.jdbc.password", "token-generate ledger.admin.token", "token-generate ledger.mcp.token",
                "driver-register", " setup ", "\"%VI_SYS32%\\sc.exe\" config", "\" start || exit /b 1");
        int from = 0;
        for (String fragment : order) {
            int found = first(cmd.subList(from, cmd.size()), fragment);
            assertThat(found).as(fragment + " after position " + from).isNotNegative();
            from += found;
        }
        assertThat(containing(cmd, "secret-set")).allSatisfy(line -> assertThat(line).contains(" --if-absent"));
        assertThat(containing(cmd, "--copy-to")).hasSize(1).allSatisfy(line -> assertThat(line).contains("ledger.mcp.token"));

        List<String> all = lines(SH);
        for (String command : List.of("useradd ", "runuser -u", "systemctl ")) {
            int index = firstOfRun(all, command);
            assertThat(index).as(command).isPositive();
            assertThat(all.get(index - 1).strip()).as("the line above %s", command).startsWith("#");
        }
        assertThat(containing(shCode(), "secret-set")).allSatisfy(line -> assertThat(line).contains("--if-absent"));
    }

    /** The index of the first line of the first run of lines that start with the command (or run it by as_svc is no start). */
    private static int firstOfRun(List<String> all, String command) {
        for (int i = 0; i < all.size(); i++) {
            String line = all.get(i).strip();
            if (line.startsWith(command) && !line.startsWith("#")) {
                return i;
            }
        }
        return -1;
    }

    @Test
    @DisplayName("SET-050: install.sh calls setup with the two accounts after driver-register and after prepare-host, before the units are enabled, and has no migrate call left")
    void set050_installShCallsSetup() {
        List<String> code = shCode();
        String setup = "setup --owner-account=\"$OWNER\" --app-account=\"$APP_ACCOUNT\" $STDIN";

        assertThat(code.stream().anyMatch(line -> line.contains(setup))).isTrue();
        assertThat(first(code, "prepare-host")).isLessThan(first(code, "driver-register"));
        assertThat(first(code, "driver-register")).isLessThan(first(code, "setup --owner-account"));
        assertThat(first(code, "setup --owner-account")).isLessThan(first(code, "systemctl daemon-reload"))
                .isLessThan(first(code, "systemctl enable"));
        assertThat(code).noneMatch(line -> Pattern.compile("(?<![\\w-])migrate(?![\\w-])").matcher(line).find());
    }

    @Test
    @DisplayName("SET-051: install.cmd takes the two accounts from its 5th and 6th arguments and calls setup with them after driver-register and before the services are registered, and has no migrate call left")
    void set051_installCmdCallsSetup() {
        List<String> code = cmdCode();

        assertThat(code).contains("set \"OWNER_ARG=%~5\"", "set \"APP_ARG=%~6\"");
        assertThat(containing(code, "%CLI% setup ")).isNotEmpty()
                .allSatisfy(line -> assertThat(line).contains("\"--owner-account=%OWNER_ARG%\" \"--app-account=%APP_ARG%\""));
        assertThat(first(code, "driver-register")).isLessThan(first(code, "%CLI% setup "));
        assertThat(first(code, "%CLI% setup ")).isLessThan(first(code, "\" install && \"%VI_SYS32%\\sc.exe\" config"));
        assertThat(code).noneMatch(line -> Pattern.compile("(?<![\\w-])migrate(?![\\w-])").matcher(line).find());
    }

    @Test
    @DisplayName("FUP-INS-01: both installers give the --stdin flag to secret-set ledger.jdbc.password --if-absent first and to setup, install.cmd takes the flag as an optional first argument that is shifted off, and no other command reads it and no password is an argument")
    void fupIns01_theStdinContract() {
        List<String> sh = shCode();
        List<String> cmd = cmdCode();

        // install.cmd: marked and shifted off, so that the positions of the other arguments are those of before
        int flag = first(cmd, "if /i \"%~1\"==\"--stdin\" (");
        assertThat(cmd.subList(flag, flag + 3)).containsExactly("if /i \"%~1\"==\"--stdin\" (", "  set \"STDIN=--stdin\"", "  shift");
        assertThat(cmd).contains("set \"JARS_ARG=%~1\"", "set \"WINSW_ARG=%~2\"", "set \"DRV_JAR_ARG=%~3\"", "set \"DRV_CLS_ARG=%~4\"");
        // the commands that read it, in the order of the script (host-update provision is the optional schema update)
        List<String> shCommands = commandsReading(sh, "$STDIN");
        List<String> cmdCommands = commandsReading(cmd, "%STDIN%");
        assertThat(shCommands).containsSubsequence("secret-set ledger.jdbc.password --if-absent", "setup");
        assertThat(cmdCommands).containsSubsequence("secret-set ledger.jdbc.password --if-absent", "setup");
        assertThat(shCommands).isSubsetOf("secret-set ledger.jdbc.password --if-absent", "host-update provision", "setup");
        assertThat(cmdCommands).isSubsetOf("secret-set ledger.jdbc.password --if-absent", "host-update provision", "setup");
        assertThat(shCommands.getFirst()).isEqualTo("secret-set ledger.jdbc.password --if-absent");
        assertThat(cmdCommands.getFirst()).isEqualTo("secret-set ledger.jdbc.password --if-absent");
        for (String line : sh) {
            assertThat(carriesSecret(line)).as(line).isFalse();
        }
        for (String line : cmd) {
            assertThat(carriesSecret(line)).as(line).isFalse();
        }
    }

    /** Whether a line gives a password, a token or a secret as the value of an option (the two options that name the secret store are none). */
    private static boolean carriesSecret(String line) {
        Matcher option = Pattern.compile("--([a-z.-]+)=").matcher(line);
        while (option.find()) {
            String name = option.group(1);
            if (!"ledger.secrets.home".equals(name) && !"ledger.secrets.instance".equals(name)
                    && (name.contains("password") || name.contains("token") || name.contains("secret"))) {
                return true;
            }
        }
        return false;
    }

    /** Which command of the script a line that holds the flag belongs to, in the order of the script. */
    private static List<String> commandsReading(List<String> code, String flag) {
        List<String> commands = new ArrayList<>();
        for (String line : code) {
            if (!line.contains(flag) || line.contains("set \"STDIN=") || line.contains("STDIN=--stdin")) {
                continue;
            }
            if (line.contains("secret-set ledger.jdbc.password --if-absent")) {
                commands.add("secret-set ledger.jdbc.password --if-absent");
            } else if (line.contains("host-update provision")) {
                commands.add("host-update provision");
            } else if (line.contains(" setup ")) {
                commands.add("setup");
            } else if (!line.contains("prompt_if_empty") && !line.contains("[ -n \"$STDIN\" ]") && !line.contains("-z \"$STDIN\"")) {
                commands.add("OTHER: " + line.strip());
            }
        }
        return commands;
    }

    @Test
    @DisplayName("CLI-PRN-04: the final hint of install.cmd takes the port of the MCP server from the variable that the option --mcp-port of the render options sets, and the script holds no literal 127.0.0.1 port or default port number")
    void cliPrn04_theHintTakesThePortFromTheOption() {
        List<String> code = cmdCode();
        String text = String.join("\n", code);
        String hint = code.stream().filter(line -> line.startsWith("echo install.cmd: done.")).findFirst().orElseThrow();

        assertThat(hint).contains("mcp-check --url=http://127.0.0.1:%MCPPORT%/mcp");
        // the variable is read from --mcp-port of the more options when they have it (both the = and the space form)
        assertThat(text).contains("'--mcp-port(?:=|\\s+)(\\S*)'", "$m=$mo[0].Groups[1].Value", "set \"MCPPORT=%%A\"");
        // no literal port after 127.0.0.1 in the hint or anywhere else in the code; the one other address with a port that the script
        // has is the example of the JDBC URL that it asks for (the address of the database, not of the MCP server)
        assertThat(hint).doesNotContainPattern("127\\.0\\.0\\.1:[0-9]");
        assertThat(containing(code, "127.0.0.1:")).filteredOn(line -> !line.contains("jdbc:postgresql://")).containsExactly(hint);
        assertThat(code.stream().filter(line -> !line.contains("jdbc:postgresql://")).collect(Collectors.joining("\n")))
                .doesNotContainPattern("127\\.0\\.0\\.1:[0-9]");
        assertThat(text).doesNotContain("8765").doesNotContain("8865");
    }

    // ---- PCS-004, M1X-030 -------------------------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = { SH, CMD })
    @DisplayName("PCS-004: neither installer has nginx, --tls-acme, --acme-*, --agree-tos, tls-issue, tls-renew, seal-host, a timer, --nginx-conf, --tls-certificate or --tls-key, and the header names no proxy product")
    void pcs004_theRemovedWordsAreGone(String script) {
        String text = Repository.read(script).toLowerCase(Locale.ROOT);
        String header = lines(script).stream().limit(40).collect(Collectors.joining("\n")).toLowerCase(Locale.ROOT);

        for (String word : List.of("nginx", "--tls-acme", "--acme-", "--agree-tos", "tls-issue", "tls-renew", "seal-host", "timer",
                "--nginx-conf", "--tls-certificate", "--tls-key")) {
            assertThat(text).as("%s in %s", word, script).doesNotContain(word);
        }
        for (String product : List.of("nginx", "apache", "caddy", "haproxy", "traefik", "envoy", "cloudflare")) {
            assertThat(header).as("%s in the header of %s", product, script).doesNotContain(product);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { SH, CMD })
    @DisplayName("M1X-030: neither installer has --from-1x-env, secret-import-1x, a word of a 1.x environment file, a .1x-backup or the removed tool ledger-migrate-1x, and one sentence in the header says that a 1.x installation cannot be upgraded")
    void m1x030_theInstallersKnowNothingOf1x(String script) {
        String text = Repository.read(script);
        String header = lines(script).stream().limit(40).collect(Collectors.joining("\n"));

        assertThat(text).doesNotContain("--from-1x-env", "secret-import-1x", ".1x-backup", "1x-env", "import-legacy", "retire-legacy",
                "stop-1x", "import-secrets-1x", "import-1x", "retire-1x", "ledger-migrate-1x", "pg-ledger-mcp", "DBHUB");
        assertThat(text.toLowerCase(Locale.ROOT)).doesNotContain("environment file");
        assertThat(header.lines().filter(line -> line.contains("1.x")).toList()).hasSize(1)
                .allSatisfy(line -> assertThat(line)
                        .contains("A 1.x installation cannot be upgraded by this release (see the compatibility policy)."));
    }

    // ---- install.sh, the two lines that read a default (run by sh) --------------------------------------------

    /** The lines of install.sh that read the default name and the two default ports, from the test of the name to the port of the admin web. */
    private static String defaultLinesOfInstallSh() {
        List<String> all = lines(SH);
        int from = all.indexOf("if [ -z \"$NAME\" ]; then");
        int to = -1;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).startsWith("[ -n \"$ADMIN_PORT_VAL\" ]")) {
                to = i;
            }
        }
        assertThat(from).isNotNegative();
        assertThat(to).isGreaterThan(from);
        return String.join("\n", all.subList(from, to + 1));
    }

    private record Run(int exit, String out, String err) {
    }

    /**
     * Runs the default lines of install.sh with a function in the place of Java: the answers are given by the environment of the
     * run ({@code ANSWER_<what>} is the output and {@code FAIL_<what>} the exit status of {@code install-default <what>}).
     */
    private static Run runDefaults(Path tmp, String presetName, Map<String, String> environment) throws Exception {
        String harness = "set -eu\n"
                + "JAVA=answer_default\nJVM_OPTS=-Duser.timezone=UTC\nJARS=/jars\nMCP_PORT_VAL=\nADMIN_PORT_VAL=\nNAME=" + presetName + "\n"
                + "die() { echo \"install.sh: $*\" >&2; exit 1; }\n"
                + "answer_default() {\n"
                + "  for last; do :; done\n"
                + "  case $last in\n"
                + "    instance-name) printf '%s\\n' \"${ANSWER_NAME-}\"; return \"${FAIL_NAME:-0}\" ;;\n"
                + "    mcp-port) printf '%s\\n' \"${ANSWER_MCP-}\"; return \"${FAIL_MCP:-0}\" ;;\n"
                + "    admin-port) printf '%s\\n' \"${ANSWER_ADMIN-}\"; return \"${FAIL_ADMIN:-0}\" ;;\n"
                + "  esac\n"
                + "  return 99\n"
                + "}\n"
                + defaultLinesOfInstallSh() + "\n"
                + "echo \"NAME=$NAME MCP=$MCP_PORT_VAL ADMIN=$ADMIN_PORT_VAL\"\n";
        Path script = Files.writeString(tmp.resolve("defaults-" + System.nanoTime() + ".sh"), harness, StandardCharsets.UTF_8);
        ProcessBuilder builder = new ProcessBuilder("sh", script.toString());
        ChildEnvironment.putAll(builder.environment(), environment);
        Process process = builder.start();
        String out;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            out = processReader.lines().collect(Collectors.joining("\n"));
        }
        String err;
        try (BufferedReader processErrorReader = process.errorReader(StandardCharsets.UTF_8)) {
            err = processErrorReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
        return new Run(process.exitValue(), out, err);
    }

    @Test
    @DisplayName("install.sh stops with the name of the step when install-default fails, refuses a value that is no instance name (empty, a capital or another character, a hyphen first or last, more than 23 characters) before it is used, and takes a good one as before")
    void w7Ins01_theDefaultNameIsCheckedBeforeItIsUsed(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(org.veridger.testing.HostShells.hasPosixShell(), "needs /bin/sh: install.sh is tested where it runs");
        Map<String, String> good = Map.of("ANSWER_NAME", "veridger", "ANSWER_MCP", "8765", "ANSWER_ADMIN", "8865");

        Run taken = runDefaults(tmp, "", good);
        assertThat(taken.exit()).as(taken.err()).isZero();
        assertThat(taken.out()).contains("NAME=veridger MCP=8765 ADMIN=8865");

        Run longest = runDefaults(tmp, "", Map.of("ANSWER_NAME", "a2345678901234567890123", "ANSWER_MCP", "1", "ANSWER_ADMIN", "2"));
        assertThat(longest.exit()).as("23 characters are an instance name: " + longest.err()).isZero();

        for (String bad : List.of("", "Veridger", "a_b", "1abc", "-abc", "abc-", "a2345678901234567890124x", "ab cd")) {
            Run refused = runDefaults(tmp, "", Map.of("ANSWER_NAME", bad, "ANSWER_MCP", "8765", "ANSWER_ADMIN", "8865"));
            assertThat(refused.exit()).as("[" + bad + "] " + refused.err()).isEqualTo(1);
            assertThat(refused.err()).as(bad).contains("install.sh: the install default instance-name is not an instance name");
            assertThat(refused.out()).as("nothing runs after the refusal: " + bad).doesNotContain("NAME=");
        }
        Run failed = runDefaults(tmp, "", Map.of("ANSWER_NAME", "veridger", "FAIL_NAME", "1"));
        assertThat(failed.exit()).isEqualTo(1);
        assertThat(failed.err()).contains("install.sh: install-default instance-name failed");

        Run portFailed = runDefaults(tmp, "given", Map.of("FAIL_MCP", "1", "ANSWER_MCP", "8765"));
        assertThat(portFailed.exit()).isEqualTo(1);
        assertThat(portFailed.err()).contains("install.sh: install-default mcp-port failed");
        Run adminFailed = runDefaults(tmp, "given", Map.of("ANSWER_MCP", "8765", "FAIL_ADMIN", "1"));
        assertThat(adminFailed.exit()).isEqualTo(1);
        assertThat(adminFailed.err()).contains("install.sh: install-default admin-port failed");

        // a name that was given is used as it is and Java is not asked for one (its answer here would be refused)
        Run given = runDefaults(tmp, "given", Map.of("ANSWER_NAME", "Bad Name", "ANSWER_MCP", "8765", "ANSWER_ADMIN", "8865"));
        assertThat(given.exit()).as(given.err()).isZero();
        assertThat(given.out()).contains("NAME=given MCP=8765 ADMIN=8865");
    }

    // ---- install.cmd, the lines that read a default (run by cmd.exe) ----------------------------------------------

    @ParameterizedTest
    @CsvSource({
            "instance-name, NAME, abcdefghijklmnopqrstuvwxyz0123456789-, my-ledger-2, 0, true",
            "instance-name, NAME, abcdefghijklmnopqrstuvwxyz0123456789-, x.y, 0, false",
            "mcp-port, MCPPORT, 0123456789, 8765, 0, true",
            "mcp-port, MCPPORT, 0123456789, 87a5, 0, false",
            "admin-port, ADMINPORT, 0123456789, 8865, 0, true"
    })
    @DisplayName("the line of install.cmd that reads a default takes a good value as before and stops with exit /b 1 and a message when the value has another form (the name: lower-case letters, digits and hyphens; a port: digits), run by cmd.exe with a batch file in the place of Java")
    void w7Ins02_aValueOfAnotherFormStops(String what, String variable, String allowed, String answer, String fails, boolean accepted,
            @TempDir Path tmp) throws Exception {
        requireWindows();
        Run run = runAsk(tmp, what, variable, allowed, answer, Integer.parseInt(fails));

        if (accepted) {
            assertThat(run.exit()).as(run.out()).isZero();
            assertThat(run.out()).contains(variable + "=" + answer);
        } else {
            assertThat(run.exit()).as(run.out()).isEqualTo(1);
            assertThat(run.out()).contains("install.cmd: install-default " + what + " is not of the form its value has")
                    .doesNotContain(variable + "=");
        }
    }

    @Test
    @DisplayName("the routine :ask of install.cmd holds only cmd.exe built-ins and the call of Java: no PowerShell, Python, curl or wget")
    void w7Ins02_theAskRoutineRunsOnlyJava() {
        for (String line : askRoutine(cmdCode())) {
            assertThat(line).doesNotContain("powershell", "python", "curl", "wget");
        }
    }

    @Test
    @DisplayName("install.cmd stops with exit /b 1 and a message when the marker of automatic schema updates (.schema-updates) or the metadata of the updater cannot be written: no file that the updater reads is written without a look at the result")
    void theFilesOfTheUpdaterAreWrittenOrTheInstallationStops() {
        List<String> code = cmdCode();
        assertThat(containing(code, ".schema-updates\"")).hasSize(1)
                .allMatch(line -> line.contains("|| (echo install.cmd: failed to write the marker of automatic schema updates")
                        && line.endsWith("& exit /b 1)"));
        assertThat(containing(code, ".installed-version")).isNotEmpty()
                .allMatch(line -> !line.contains("WriteAllText") || line.contains("|| (echo install.cmd: failed to write updater metadata"));
    }

    @Test
    @DisplayName("systemd_quote of install.sh (run by sh as the script has it) writes one word of a systemd command line: in double quotes, with backslash, double quote, % and $ escaped, so that systemd expands no specifier and no variable of a path")
    void theUnitOfTheUpdaterQuotesEveryCharacterThatSystemdReads(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(org.veridger.testing.HostShells.hasPosixShell(), "needs /bin/sh: install.sh is tested where it runs");
        String text = Repository.read(SH);
        int start = text.indexOf("  systemd_quote() {\n");
        int end = text.indexOf("\n  }\n", start);
        assertThat(start).isPositive();
        assertThat(end).isGreaterThan(start);
        Path harness = Files.writeString(tmp.resolve("quote.sh"), text.substring(start, end + 5) + "systemd_quote \"$1\"\n",
                StandardCharsets.UTF_8);
        String path = "/opt/my java %1 $HOME\\bin\"q/java";
        Process process = new ProcessBuilder("sh", harness.toString().replace('\\', '/'), path).redirectErrorStream(true).start();
        String out;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            out = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as(out).isTrue();
        assertThat(process.exitValue()).as(out).isZero();
        assertThat(out).isEqualTo("\"" + path.replace("\\", "\\\\").replace("\"", "\\\"").replace("%", "%%").replace("$", "$$") + "\"");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "8765 | 8865 | '' | 8765:8865",
            "8765 | 8865 | --mcp-port=9000 --admin-port 9001 | 9000:9001",
            "8765 | 8865 | --mcp-port=65535 | 65535:8865",
            "8765 | 8865 | --mcp-port=9999999999999 | ",
            "8765 | 8865 | --mcp-port=0 | ",
            "8765 | 8865 | --admin-port=65536 | ",
            "8765 | 8865 | --mcp-port=abc | ",
            "8765 | 8865 | --mcp-port=9000 --mcp-port=9001 | ",
            "8765 | 8865 | --admin-port=9001 --admin-port=9001 | ",
            "87a5 | 8865 | '' | "
    })
    @DisplayName("the lines of install.cmd that check the two ports (run by cmd.exe as the script has them) take a default or the value of --mcp-port and --admin-port in the = and the space form, and stop with 'invalid port value' and exit /b 1 for a number of more than five digits, 0, more than 65535, a value that is no number, an option given twice and a default that is no number")
    void thePortLinesRefuseEveryValueThatIsNoPort(String mcp, String admin, String more, String expected, @TempDir Path tmp)
            throws Exception {
        requireWindows();
        List<String> all = lines(CMD);
        int from = all.indexOf("set \"MCPPORT=\" & set \"ADMINPORT=\"");
        int admin2 = all.indexOf("if not defined ADMINPORT (");
        assertThat(from).isNotNegative();
        assertThat(admin2).isGreaterThan(from);
        int to = admin2;
        while (!")".equals(all.get(to).strip())) {
            to++;
        }
        String systemFolder = Path.of(System.getenv("SystemRoot"), "System32").toString();
        List<String> script = new ArrayList<>(List.of("@echo off", "setlocal EnableExtensions DisableDelayedExpansion",
                "set \"VI_SYS32=" + systemFolder + "\""));
        script.addAll(all.subList(from, to + 1));
        script.add("echo PORTS=%MCPPORT%:%ADMINPORT%");
        script.add("exit /b 0");
        Path file = tmp.resolve("ports.cmd");
        Files.writeString(file, String.join("\r\n", script) + "\r\n", StandardCharsets.US_ASCII);
        ProcessBuilder builder = new ProcessBuilder("cmd.exe", "/d", "/c", file.toString()).redirectErrorStream(true);
        ChildEnvironment.remove(builder.environment(), "PSModulePath");
        ChildEnvironment.put(builder.environment(), "VI_MCP", mcp);
        ChildEnvironment.put(builder.environment(), "VI_ADMIN", admin);
        if (more.isEmpty()) {
            ChildEnvironment.remove(builder.environment(), "VI_MORE");
        } else {
            ChildEnvironment.put(builder.environment(), "VI_MORE", more);
        }
        Process process = builder.start();
        String out;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.ISO_8859_1)) {
            out = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as(out).isTrue();

        if (expected == null) {
            assertThat(process.exitValue()).as(out).isEqualTo(1);
            assertThat(out).contains("install.cmd: invalid port value").doesNotContain("PORTS=");
        } else {
            assertThat(process.exitValue()).as(out).isZero();
            assertThat(out).contains("PORTS=" + expected);
        }
    }

    @Test
    @DisplayName("install.cmd :ask fails cleanly without touching the drive root when VI_STAGE is unset or points to a missing folder")
    void askStopsWhenStagingFolderIsMissingOrAbsent(@TempDir Path tmp) throws Exception {
        requireWindows();

        Run unset = runAskWithStage(tmp, "instance-name", "NAME", "abcdefghijklmnopqrstuvwxyz0123456789-", "veridger", 0, null);
        assertThat(unset.exit()).as(unset.out()).isEqualTo(1);
        assertThat(unset.out()).contains("install.cmd: staging folder is not set")
                .doesNotContain("Access is denied")
                .doesNotContain("NAME=");

        Path missingStage = tmp.resolve("does-not-exist-stage");
        Run missing = runAskWithStage(tmp, "instance-name", "NAME", "abcdefghijklmnopqrstuvwxyz0123456789-", "veridger", 0, missingStage);
        assertThat(missing.exit()).as(missing.out()).isEqualTo(1);
        assertThat(missing.out()).contains("install.cmd: staging folder does not exist")
                .doesNotContain("Access is denied")
                .doesNotContain("NAME=");
    }

    private static void requireWindows() {
        Assumptions.assumeTrue(org.veridger.testing.HostShells.hasCmdExe(), "needs the cmd.exe of Windows");
    }

    /**
     * Runs the call of the routine {@code :ask} of install.cmd exactly as the script writes it (the routine and the call line are cut
     * out of the file) with a batch file that answers like {@code ledger-cli.jar install-default}.
     *
     * <p>The routine starts Java with {@code "%JAVA%" ...} and no {@code call}: a batch file in the place of Java would take over
     * the batch of the routine ("cannot find the batch label specified - ask" when it ends), as a real {@code java.exe} never does.
     * So {@code JAVA} is {@code cmd.exe} and the options of the JVM are {@code /d /c call <fake>}: the real program runs, as a process,
     * the batch file that plays Java and gives back its exit status. The answer of the routine goes to a file in {@code VI_STAGE}
     * (a staging folder of the test). The code page of the console is UTF-8 so that the output is read as it is written.
     */
    private static Run runAsk(Path tmp, String what, String variable, String allowed, String answer, int status) throws Exception {
        Path stage = Files.createDirectories(tmp.resolve("stage"));
        return runAskWithStage(tmp, what, variable, allowed, answer, status, stage);
    }

    private static Run runAskWithStage(Path tmp, String what, String variable, String allowed, String answer, int status, Path stage)
            throws Exception {
        List<String> code = cmdCode();
        String call = code.stream().filter(line -> line.contains("call :ask " + what + " " + variable + " ")).findFirst()
                .orElseThrow(() -> new AssertionError("install.cmd has no call of :ask for " + what));
        assertThat(call).contains(allowed).endsWith("|| exit /b 1");
        Path fake = tmp.resolve("fake-java.cmd");
        Files.writeString(fake, "@echo off\r\nif defined FAKE_ANSWER (echo %FAKE_ANSWER%)\r\nexit /b %FAKE_STATUS%\r\n",
                StandardCharsets.US_ASCII);
        List<String> script = new ArrayList<>(List.of("@echo off", "chcp 65001 >nul", "setlocal EnableExtensions DisableDelayedExpansion",
                "set \"JAVA=cmd.exe\"", "set \"JVMOPTS=/d /c call \"" + fake + "\"\"", "set \"CLIJAR=C:/none/ledger-cli.jar\"",
                "set \"NAME=\""));
        script.add(call.replaceFirst("^if \"%NAME%\"==\"\" ", ""));
        script.add("echo " + variable + "=%" + variable + "%");
        script.add("exit /b 0");
        script.addAll(askRoutine(code));
        Path file = tmp.resolve("ask-" + System.nanoTime() + ".cmd");
        Files.writeString(file, String.join("\r\n", script) + "\r\n", StandardCharsets.US_ASCII);
        ProcessBuilder builder = new ProcessBuilder("cmd.exe", "/d", "/c", file.toString()).redirectErrorStream(true);
        Path systemDriveRoot = Path.of("C:\\");
        if (Files.isDirectory(systemDriveRoot)) {
            builder.directory(systemDriveRoot.toFile());
        }
        InstallerSandbox.in(tmp).apply(builder);
        ChildEnvironment.put(builder.environment(), "TEMP", tmp.toString());
        ChildEnvironment.put(builder.environment(), "TMP", tmp.toString());
        if (stage != null) {
            ChildEnvironment.put(builder.environment(), "VI_STAGE", stage.toString());
        } else {
            ChildEnvironment.remove(builder.environment(), "VI_STAGE");
        }
        if (!answer.isEmpty()) {
            ChildEnvironment.put(builder.environment(), "FAKE_ANSWER", answer);
        } else {
            ChildEnvironment.remove(builder.environment(), "FAKE_ANSWER");
        }
        ChildEnvironment.put(builder.environment(), "FAKE_STATUS", String.valueOf(status));
        Process process = builder.start();
        String out;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            out = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as(out).isTrue();
        return new Run(process.exitValue(), out, "");
    }
}
