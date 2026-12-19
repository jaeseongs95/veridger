// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import java.util.List;

/**
 * The child process helper of the Windows scripts of deploy/ (Invoke-ChildProcess): one block between two markers, the same in
 * every script. The tests that run a function of a script that starts a child put the block into their harness from here.
 */
final class WindowsChildBlock {

    static final List<String> SCRIPTS = List.of("deploy/install.cmd", "deploy/install-hook.cmd", "deploy/veridger-updater.cmd");
    static final String BEGIN = "# --- begin child process ---";
    static final String END = "# --- end child process ---";

    private WindowsChildBlock() {
    }

    /** The block of {@code script}, from its begin marker to its end marker, with LF line ends. */
    static String of(String script) {
        String text = Repository.read(script).replace("\r\n", "\n");
        int begin = text.indexOf(BEGIN);
        int end = text.indexOf(END);
        if (begin < 0 || end < begin || text.indexOf(BEGIN, begin + 1) >= 0) {
            throw new AssertionError(script + " does not hold the child process block once, between its two markers");
        }
        return text.substring(begin, end + END.length());
    }
}
