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
 * The Windows scripts of the product wait for a child with WaitForExit, never with Start-Process -Wait: Windows PowerShell 5.1
 * checks a -Wait child about once a second, so each signature check, smoke test or plan run of an installation waited up to a
 * second after the child had ended.
 */
class WindowsScriptsChildWaitTest {

    private static final Pattern START = Pattern.compile("\\$(\\w+)\\s*=\\s*Start-Process\\b", Pattern.CASE_INSENSITIVE);

    @Test
    @DisplayName("every Start-Process of a Windows script of deploy/ is -PassThru without -Wait and is followed by reading the Handle "
            + "of the child and WaitForExit")
    void theWindowsScriptsWaitForAChildWithWaitForExit() {
        List<Path> scripts = Repository.files("deploy", ".cmd");
        assertThat(scripts).isNotEmpty();
        int starts = 0;
        List<String> wrong = new ArrayList<>();
        for (Path script : scripts) {
            String[] lines = Repository.read(script).split("\\R", -1);
            for (int i = 0; i < lines.length; i++) {
                String code = lines[i].strip();
                if (code.startsWith("#") || !code.toLowerCase(Locale.ROOT).contains("start-process")) {
                    continue;
                }
                starts++;
                Matcher start = START.matcher(code);
                String where = script.getFileName() + ":" + (i + 1);
                if (!start.find() || code.matches("(?i).*\\s-Wait\\b.*") || !code.matches("(?i).*\\s-PassThru\\b.*")) {
                    wrong.add(where + " " + code);
                    continue;
                }
                String run = start.group(1);
                String next = i + 1 < lines.length ? lines[i + 1].strip() : "";
                String expected = "$null = $" + run + ".Handle; $" + run + ".WaitForExit()";
                if (!expected.equals(next)) {
                    wrong.add(where + " is not followed by reading the Handle and WaitForExit: " + next);
                }
            }
        }
        assertThat(wrong).isEmpty();
        assertThat(starts).as("the signature checks, the smoke test and the plan run").isEqualTo(5);
    }
}
