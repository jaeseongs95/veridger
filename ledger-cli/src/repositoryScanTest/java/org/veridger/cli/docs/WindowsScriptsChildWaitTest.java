// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The Windows scripts of the product run a child program through one helper, Invoke-ChildProcess, that waits for the exit of the
 * process itself (WaitForExit) with a time limit and ends a child that outlives it: never with Start-Process -Wait, which Windows
 * PowerShell 5.1 checks about once a second, and never without a limit. The helper is one block, the same in every script.
 */
class WindowsScriptsChildWaitTest {

    private static final List<String> SCRIPTS = WindowsChildBlock.SCRIPTS;
    private static final Pattern CALL = Pattern.compile("Invoke-ChildProcess\\s+(.+)\\s+(\\d+)\\s*$");

    @Test
    @DisplayName("every Windows script of deploy/ that runs a child carries the same child process helper, and no script starts a process another way")
    void oneHelperInEveryScript() {
        String first = WindowsChildBlock.of(SCRIPTS.getFirst());
        for (String script : SCRIPTS) {
            assertThat(WindowsChildBlock.of(script)).as("the block of %s is the one of %s", script, SCRIPTS.getFirst()).isEqualTo(first);
        }
        List<String> others = new ArrayList<>();
        for (Path script : Repository.files("deploy", ".cmd")) {
            String[] lines = Repository.read(script).split("\\R", -1);
            for (int i = 0; i < lines.length; i++) {
                String code = lines[i].strip();
                if (!code.startsWith("#") && code.toLowerCase(Locale.ROOT).contains("start-process")) {
                    others.add(script.getFileName() + ":" + (i + 1) + " " + code);
                }
            }
        }
        assertThat(others).as("Start-Process outside the helper").isEmpty();
    }

    @Test
    @DisplayName("each run of a child names its time limit: two minutes for ssh-keygen and the hook smoke test, ten for the schema plan of the updater, and for the database backup and migration of the updater a quarter of an hour above the limits of their database commands (4 h 15 min and 2 h 15 min)")
    void everyRunHasALimit() {
        List<String> limits = new ArrayList<>();
        for (String script : SCRIPTS) {
            for (String line : Repository.read(script).split("\\R", -1)) {
                String code = line.strip();
                if (code.startsWith("#") || code.startsWith("function Invoke-ChildProcess")) {
                    continue;
                }
                Matcher call = CALL.matcher(code);
                if (call.find()) {
                    limits.add(Path.of(script).getFileName() + " " + call.group(2));
                }
            }
        }
        assertThat(limits).containsExactlyInAnyOrder("install.cmd 120", "install-hook.cmd 120", "install-hook.cmd 120",
                "veridger-updater.cmd 120", "veridger-updater.cmd 600", "veridger-updater.cmd 15300", "veridger-updater.cmd 8100");
    }

    @Test
    @DisplayName("the PowerShell part of the updater runs no Java directly (& $java): every run of ledger-cli.jar goes through the child process helper and its time limit")
    void theUpdaterRunsNoJavaWithoutALimit() {
        List<String> direct = new ArrayList<>();
        String[] lines = Repository.read("deploy/veridger-updater.cmd").split("\\R", -1);
        for (int i = 0; i < lines.length; i++) {
            String code = lines[i].strip();
            if (!code.startsWith("#") && code.matches("(?i)^&\\s*\\$java\\b.*")) {
                direct.add((i + 1) + " " + code);
            }
        }
        assertThat(direct).as("direct runs of Java in veridger-updater.cmd").isEmpty();
    }
}
