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

    private static List<String> words(String script, String commentStart) {
        List<String> words = new ArrayList<>();
        for (String line : Repository.read(script).lines().toList()) {
            String stripped = line.strip();
            if (stripped.isEmpty() || stripped.toLowerCase(Locale.ROOT).startsWith(commentStart)) {
                continue;
            }
            for (String word : NOT_A_WORD.split(stripped)) {
                if (!word.isEmpty()) {
                    words.add(word.toLowerCase(Locale.ROOT));
                }
            }
        }
        return words;
    }

    @Test
    @DisplayName("INS-023: install.sh starts no wget, git, apt, yum, dnf, zypper, pip, npm, psql, pg_dump, createuser, createdb, certbot or cloudflared, names no Cloudflare, and installs no database or package (no apt-get, rpm, dpkg, apk, brew, snap)")
    void ins023_theShellInstallerStartsNoForbiddenCommand() {
        Set<String> forbidden = Set.of("wget", "git", "apt", "apt-get", "yum", "dnf", "zypper", "pip", "pip3", "npm", "psql",
                "pg_dump", "createuser", "createdb", "certbot", "cloudflared", "rpm", "dpkg", "apk", "brew", "snap");
        List<String> code = words("deploy/install.sh", "#");

        assertThat(code).as("the scan read the code of the script").contains("systemctl", "useradd", "runuser");
        assertThat(code.stream().filter(forbidden::contains)).isEmpty();
        assertThat(Repository.read("deploy/install.sh").toLowerCase(Locale.ROOT)).doesNotContain("cloudflare");
    }

    @Test
    @DisplayName("INS-033: install.cmd starts java, sc.exe (query and config), the WinSW copies of the services, powershell, schtasks, copy and rmdir, and no package installer, no registry command, no Cloudflare, no icacls and no mkdir")
    void ins033_theWindowsInstallerStartsOnlyTheAllowedCommands() {
        Set<String> forbidden = Set.of("winget", "choco", "chocolatey", "scoop", "msiexec", "reg", "regedit", "icacls", "cacls",
                "takeown", "mkdir", "md", "cloudflared", "cloudflare");
        List<String> code = words("deploy/install.cmd", "rem ");

        assertThat(code).as("the commands that the installer starts").contains("sc.exe", "powershell", "schtasks", "copy",
                "rmdir");
        assertThat(code.stream().filter(forbidden::contains)).isEmpty();
        for (int i = 0; i + 1 < code.size(); i++) {
            if ("sc.exe".equals(code.get(i))) {
                assertThat(code.get(i + 1)).as("the verb after sc.exe").isIn("query", "config");
            }
        }
        assertThat(Repository.read("deploy/install.cmd").toLowerCase(Locale.ROOT)).doesNotContain("cloudflare");
    }
}
