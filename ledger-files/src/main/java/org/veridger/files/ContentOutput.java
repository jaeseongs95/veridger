// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Objects;

/**
 * The stream through which the content of a new file is written ({@link PinnedDirectory.Content}). It does not own the file:
 * closing it only ends the content, and what is written after that is refused instead of reaching a file that is in its place.
 */
final class ContentOutput extends OutputStream {

    /** Writes a piece into the open file, all of it. */
    @FunctionalInterface
    interface Piece {
        void write(byte[] bytes, int offset, int length) throws IOException;
    }

    private final Piece piece;
    private boolean ended;

    ContentOutput(Piece piece) {
        this.piece = piece;
    }

    @Override
    public void write(int value) throws IOException {
        write(new byte[] {(byte) value}, 0, 1);
    }

    @Override
    public void write(byte[] bytes, int offset, int length) throws IOException {
        Objects.checkFromIndexSize(offset, length, bytes.length);
        if (ended) {
            throw new IOException("the content of the file has ended");
        }
        piece.write(bytes, offset, length);
    }

    @Override
    public void close() {
        ended = true;
    }
}
