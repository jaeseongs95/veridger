// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.files.PathGuards;

/**
 * The paths that a person gives a command, read through the one check of {@link PathGuards}: a refused path is a usage error with
 * the error code of the command.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class CliPaths {

    /**
     * The text of the small plain file {@code path} ({@link PathGuards#readPlainFile}), without a byte order mark. A file that is
     * not UTF-8 is a {@link java.nio.charset.CharacterCodingException}.
     */
    public static String readText(Path path, int maxBytes) throws IOException {
        String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(PathGuards.readPlainFile(path, maxBytes))).toString();
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    /** The absolute, normalized path of {@code raw} ({@link PathGuards#userPath}), or a usage error with {@code code}. */
    public static Path given(String raw, ErrorKey code) {
        try {
            return PathGuards.userPath(raw).toAbsolutePath();
        } catch (InvalidPathException refused) {
            throw new UsageException(code, refused, raw);
        }
    }

    /**
     * A file that the command reads: {@link #given}, and every folder above it an existing plain folder, never a symbolic link or
     * a reparse point ({@link PathGuards#requirePlainDirectories}). The file itself is opened without following links by its
     * reader.
     */
    public static Path input(String raw, ErrorKey code) {
        Path path = given(raw, code);
        Path parent = path.getParent();
        if (parent != null) {
            try {
                PathGuards.requirePlainDirectories(parent, true);
            } catch (IOException refused) {
                throw new UsageException(code, refused, raw);
            }
        }
        return path;
    }
}
