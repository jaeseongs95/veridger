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
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * INS-023 and INS-033: the commands that the two server installers start. The scripts are read as text; a word is a
 * command when it stands in the code of the script (a comment line is not code), whole and in lower case.
 */
@VeridgerKind("UNIT")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6147")
    @Test
    @DisplayName("INS-023: install.sh starts only native bootstrap tools and ledger-server-tool.jar, never package managers, database tools, scripting engines, or Cloudflare")
    void ins023_theShellInstallerStartsNoForbiddenCommand() {
        Set<String> forbidden = Set.of("wget", "git", "apt", "apt-get", "yum", "dnf", "zypper", "pip", "pip3", "npm", "psql",
                "createuser", "createdb", "certbot", "cloudflared", "rpm", "dpkg", "apk", "brew", "snap",
                "powershell", "powershell.exe", "pwsh", "python", "python3");
        List<String> code = words("deploy/install.sh", "#");

        assertThat(code).as("the scan read the code of the script").contains("curl", "ssh-keygen", "sha256sum", "ledger-server-tool.jar");
        assertThat(code.stream().filter(forbidden::contains)).isEmpty();
        assertThat(Repository.read("deploy/install.sh").toLowerCase(Locale.ROOT)).doesNotContain("cloudflare");
        assertThat(wordsAsWritten("deploy/install.sh", "#")).doesNotContain("pg_dump");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6148")
    @Test
    @DisplayName("INS-033: install.cmd starts only stock Windows bootstrap tools, copy, rmdir, and ledger-server-tool.jar, never scripting engines, package installers, registry tools, takeown, cacls, or Cloudflare")
    void ins033_theWindowsInstallerStartsOnlyTheAllowedCommands() {
        Set<String> forbidden = Set.of("winget", "choco", "chocolatey", "scoop", "msiexec", "reg", "regedit", "cacls",
                "takeown", "cloudflared", "cloudflare", "powershell", "powershell.exe", "pwsh", "python", "python3");
        List<String> code = words("deploy/install.cmd", "rem ");

        assertThat(code).as("the commands that the installer starts")
                .contains("curl.exe", "ssh-keygen.exe", "certutil.exe", "icacls.exe", "copy", "rmdir", "ledger-server-tool.jar");
        assertThat(code.stream().filter(forbidden::contains)).isEmpty();
        assertThat(Repository.read("deploy/install.cmd").toLowerCase(Locale.ROOT)).doesNotContain("cloudflare");
    }
}
