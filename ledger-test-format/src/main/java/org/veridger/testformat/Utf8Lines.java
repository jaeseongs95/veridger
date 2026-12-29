// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testformat;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import lombok.AccessLevel;
import lombok.Getter;
import org.jspecify.annotations.Nullable;

/**
 * Reads UTF-8 lines bounded to {@link IngestLimits#MAX_LINE_BYTES} bytes, refusing malformed UTF-8. It looks at each byte, so
 * it takes them from a buffer: the stream of a file would ask the system for each of them.
 */
final class Utf8Lines {

    private final InputStream in;
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream(256);
    private final CharsetDecoder utf8 = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
    @Getter(AccessLevel.PACKAGE)
    private long number;
    private boolean eof;

    Utf8Lines(InputStream content) {
        this.in = new BufferedInputStream(content);
    }

    @Nullable String next() throws IOException {
        if (eof) {
            return null;
        }
        buffer.reset();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                number++;
                return decode(stripCr(buffer.toByteArray()));
            }
            if (buffer.size() >= IngestLimits.MAX_LINE_BYTES) {
                throw new IngestFormatException(IngestProblem.LINE_TOO_LONG, number + 1);
            }
            buffer.write(b);
        }
        eof = true;
        if (buffer.size() == 0) {
            return null;
        }
        number++;
        return decode(stripCr(buffer.toByteArray()));
    }

    private byte[] stripCr(byte[] bytes) {
        if (bytes.length > 0 && bytes[bytes.length - 1] == '\r') {
            byte[] trimmed = new byte[bytes.length - 1];
            System.arraycopy(bytes, 0, trimmed, 0, trimmed.length);
            return trimmed;
        }
        return bytes;
    }

    private String decode(byte[] bytes) {
        try {
            utf8.reset();
            String decoded = utf8.decode(ByteBuffer.wrap(bytes)).toString();
            if (number == 1 && !decoded.isEmpty() && decoded.charAt(0) == '\uFEFF') {
                return decoded.substring(1);
            }
            return decoded;
        } catch (CharacterCodingException bad) {
            throw new IngestFormatException(IngestProblem.BAD_ENCODING, number);
        }
    }
}
