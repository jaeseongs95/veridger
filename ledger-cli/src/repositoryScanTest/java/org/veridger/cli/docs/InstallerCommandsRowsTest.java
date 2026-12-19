// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * INS-023 and INS-033: the commands that the two server installers start. The scripts are read as text; a word is a
 * command when it stands in the code of the script (a comment line is not code), whole and in lower case.
 */
class InstallerCommandsRowsTest {

    private static final Pattern NOT_A_WORD = Pattern.compile("[^A-Za-z0-9_.-]+");

    /** The lines of the code of the script: no blank line and no comment line. */
    private static List<String> codeLines(String script, String commentStart) {
        List<String> lines = new ArrayList<>();
        for (String line : Repository.read(script).lines().toList()) {
            String stripped = line.strip();
            if (!stripped.isEmpty() && !stripped.toLowerCase(Locale.ROOT).startsWith(commentStart)) {
                lines.add(stripped);
            }
        }
        return lines;
    }

    /** The words of the code of the script, in the case they are written. */
    private static List<String> wordsAsWritten(String script, String commentStart) {
        List<String> words = new ArrayList<>();
        for (String line : codeLines(script, commentStart)) {
            for (String word : NOT_A_WORD.split(line)) {
                if (!word.isEmpty()) {
                    words.add(word);
                }
            }
        }
        return words;
    }

    private static List<String> words(String script, String commentStart) {
        return wordsAsWritten(script, commentStart).stream().map(word -> word.toLowerCase(Locale.ROOT)).toList();
    }

    /**
     * The one use of the name pg_dump that the option --pg-dump of 6.0.0 allows (docs/installation.md): the variable
     * PG_DUMP carries the absolute path that the script hands to host-update provision of ledger-cli.jar; the script
     * itself never starts pg_dump.
     */
    private static final Pattern PG_DUMP_VARIABLE_LINE = Pattern.compile(
            "PG_DUMP=\\$\\{VERIDGER_PG_DUMP:-\\}"
                    + "|--pg-dump=\\*\\) PG_DUMP=\\$\\{arg#\\*=\\} ;;"
                    + "|(el)?if \\[ -n \"\\$PG_DUMP\" \\]; then"
                    + "|\"\\$JAVA\" \\$JVM_OPTS -jar \"\\$LIB/ledger-cli\\.jar\" host-update provision --lib=\"\\$LIB\" --etc=\"\\$ETC\" --driver-jar=\"\\$DRIVER_JAR\" --pg-dump=\"\\$PG_DUMP\" .*");

    @Test
    @DisplayName("INS-023: install.sh starts no wget, git, apt, yum, dnf, zypper, pip, npm, psql, pg_dump, createuser, createdb, certbot or cloudflared, names no Cloudflare, and installs no database or package (no apt-get, rpm, dpkg, apk, brew, snap)")
    void ins023_theShellInstallerStartsNoForbiddenCommand() {
        Set<String> forbidden = Set.of("wget", "git", "apt", "apt-get", "yum", "dnf", "zypper", "pip", "pip3", "npm", "psql",
                "createuser", "createdb", "certbot", "cloudflared", "rpm", "dpkg", "apk", "brew", "snap");
        List<String> code = words("deploy/install.sh", "#");

        assertThat(code).as("the scan read the code of the script").contains("systemctl", "useradd", "runuser");
        assertThat(code.stream().filter(forbidden::contains)).isEmpty();
        assertThat(Repository.read("deploy/install.sh").toLowerCase(Locale.ROOT)).doesNotContain("cloudflare");

        // pg_dump: the command in lower case is never started; the variable PG_DUMP (the path of the option --pg-dump)
        // stands only where the option allows it
        assertThat(wordsAsWritten("deploy/install.sh", "#")).doesNotContain("pg_dump");
        List<String> pgDumpLines = codeLines("deploy/install.sh", "#").stream()
                .filter(line -> line.contains("PG_DUMP")).toList();
        assertThat(pgDumpLines).as("the code lines with the variable PG_DUMP").isNotEmpty()
                .allSatisfy(line -> assertThat(PG_DUMP_VARIABLE_LINE.matcher(line).matches()).as(line).isTrue());
    }

    @Test
    @DisplayName("INS-033: install.cmd starts java, sc.exe (query and config), the WinSW copies of the services, powershell, schtasks, copy and rmdir, and no package installer, no registry command, no Cloudflare, no icacls and no mkdir")
    void ins033_theWindowsInstallerStartsOnlyTheAllowedCommands() {
        Set<String> forbidden = Set.of("winget", "choco", "chocolatey", "scoop", "msiexec", "reg", "regedit", "icacls", "cacls",
                "takeown", "mkdir", "md", "cloudflared", "cloudflare");
        List<String> code = words("deploy/install.cmd", "rem ");

        assertThat(code).as("the commands that the installer starts").contains("sc.exe", "powershell.exe", "schtasks.exe",
                "copy", "rmdir");
        assertThat(code.stream().filter(forbidden::contains)).isEmpty();
        for (int i = 0; i + 1 < code.size(); i++) {
            if ("sc.exe".equals(code.get(i))) {
                assertThat(code.get(i + 1)).as("the verb after sc.exe").isIn("query", "config");
            }
        }
        assertThat(Repository.read("deploy/install.cmd").toLowerCase(Locale.ROOT)).doesNotContain("cloudflare");
    }
}
