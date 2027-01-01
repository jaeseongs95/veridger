// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.settings;

import java.io.IOException;
import java.io.Serial;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;

/**
 * A settings file that cannot be read: which file, where and why. It has no cause and takes no text from the file or from the
 * parser, because a line of a settings file can hold a secret and whatever is thrown ends up on a terminal or in a log.
 */
@Getter
@RequiredArgsConstructor
public final class UnreadableSettingsException extends IllegalStateException {

    @Serial
    private static final long serialVersionUID = 1L;

    /** Why the file cannot be read. The parser words its problems with pieces of the file, so these words are ours. */
    public enum Problem {
        ACCESS, ENCODING, SYNTAX, DUPLICATE_KEY, ANCHOR, VALUE
    }

    private final String file;
    /** The line of the problem, from 1; 0 when there is none to name. */
    private final int line;
    /** The line where the part that has the problem begins, from 1; 0 when the parser does not say. */
    private final int startLine;
    private final Problem problem;

    static UnreadableSettingsException of(Resource resource, Problem problem) {
        return of(resource, 0, 0, problem);
    }

    static UnreadableSettingsException of(Resource resource, int line, int startLine, Problem problem) {
        String file;
        try {
            file = resource.isFile() ? resource.getFile().getAbsolutePath() : resource.getDescription();
        } catch (IOException gone) {
            file = resource.getDescription();
        }
        return new UnreadableSettingsException(file, line, startLine, problem);
    }

    @Override
    public String getMessage() {
        return "Unreadable settings file " + file + (line == 0 ? "" : ", line " + line) + ": " + problem;
    }
}
