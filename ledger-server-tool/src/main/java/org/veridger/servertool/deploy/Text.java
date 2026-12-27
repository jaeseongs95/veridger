// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** What the renderers of the deployment files share: the generated-file notice and how a line is written. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class Text {

    /** Every file the command renders says so with these words (a comment in the format of the file). */
    static final String MARKER = "Rendered by `ledger-server-tool render-deploy`";
    /** What the files of a release before 18.2.0 say instead. */
    private static final String FORMER_MARKER = "Rendered by `ledger-cli render-deploy`";
    static final String GENERATED = "# " + MARKER + " (deploy/install.sh). Do not edit: the next run replaces this file.";

    /** Whether the command rendered the file that has this text, in this release or an earlier one. */
    static boolean isRendered(String text) {
        return text.contains(MARKER) || text.contains(FORMER_MARKER);
    }

    /** One line with {@code \n} as the line end, whatever the platform is: the output is the same everywhere. */
    static void line(StringBuilder text, String line) {
        text.append(line).append('\n');
    }

    /** A YAML single-quoted scalar; the values are validated plain text ({@link DeployParameters}), so nothing is escaped. */
    static String quoted(String value) {
        return "'" + value + "'";
    }
}
