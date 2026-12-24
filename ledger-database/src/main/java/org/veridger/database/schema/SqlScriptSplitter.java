// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import java.util.ArrayList;
import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * Splits the text of a schema file into its statements at the semicolons that are not part of a comment, a string or a quoted name.
 * It reads what ANSI SQL has in a script and what the schema files use: a comment that starts with two hyphens and runs to the end of
 * its line, a block comment (which does not nest), a string in single quotes in which a doubled quote is one quote, and a name in
 * double quotes with the same rule. A semicolon inside any of these is text. The comments are dropped (a block comment leaves one
 * space), the white space of a statement is kept as it is written, and a statement is returned without its semicolon and without the
 * white space around it; a piece that holds nothing but comments or white space is no statement. A script that is read by the
 * database driver in another way (a dollar-quoted body, a vendor delimiter) is not a schema file of this project.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SqlScriptSplitter {

    private static final char SEPARATOR = ';';
    private static final String LINE_COMMENT = "--";
    private static final String BLOCK_COMMENT_START = "/*";
    private static final String BLOCK_COMMENT_END = "*/";

    /**
     * The statements of the script in the order of the script.
     *
     * @throws InfrastructureException SCHEMA_FILES_UNREADABLE when a string, a quoted name or a block comment is not closed
     *         (the text is not a script that the database would accept either)
     */
    public static List<String> split(String script) {
        List<String> statements = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int at = 0;
        while (at < script.length()) {
            at = readFrom(script, at, current, statements);
        }
        finish(current, statements);
        return List.copyOf(statements);
    }

    /** Reads the piece of the script that starts at {@code at} and returns where the next piece starts. */
    private static int readFrom(String script, int at, StringBuilder current, List<String> statements) {
        char c = script.charAt(at);
        if (c == SEPARATOR) {
            finish(current, statements);
            return at + 1;
        }
        if (script.startsWith(LINE_COMMENT, at)) {
            int end = script.indexOf('\n', at);
            return end < 0 ? script.length() : end;
        }
        if (script.startsWith(BLOCK_COMMENT_START, at)) {
            int end = script.indexOf(BLOCK_COMMENT_END, at + BLOCK_COMMENT_START.length());
            if (end < 0) {
                throw unreadable("a comment that is not closed", script, at);
            }
            current.append(' ');
            return end + BLOCK_COMMENT_END.length();
        }
        if (c == '\'' || c == '"') {
            int end = endOfQuoted(script, at, c);
            current.append(script, at, end);
            return end;
        }
        current.append(c);
        return at + 1;
    }

    /** The index after the closing quote of the string or name that opens at {@code at}; a doubled quote is part of the text. */
    private static int endOfQuoted(String script, int at, char quote) {
        int i = at + 1;
        while (i < script.length()) {
            if (script.charAt(i) != quote) {
                i++;
            } else if (i + 1 < script.length() && script.charAt(i + 1) == quote) {
                i += 2;
            } else {
                return i + 1;
            }
        }
        throw unreadable("a string or a quoted name that is not closed", script, at);
    }

    private static void finish(StringBuilder current, List<String> statements) {
        String statement = current.toString().strip();
        if (!statement.isEmpty()) {
            statements.add(statement);
        }
        current.setLength(0);
    }

    private static InfrastructureException unreadable(String what, String script, int at) {
        int line = (int) script.substring(0, at).chars().filter(c -> c == '\n').count() + 1;
        return new InfrastructureException(InfrastructureCode.SCHEMA_FILES_UNREADABLE,
                List.of("the script text (" + what + " at line " + line + ")"));
    }
}
