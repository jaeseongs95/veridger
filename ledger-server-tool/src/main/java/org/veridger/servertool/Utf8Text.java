// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** The text of a file whose bytes have to be UTF-8. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class Utf8Text {

    /**
     * Decodes {@code bytes}. Bytes that are no UTF-8 are refused and never replaced by another character: a replaced one would be
     * written back into a settings file, or be a part of a password.
     *
     * @param label what the refusal calls the file
     */
    public static String decode(byte[] bytes, String label) throws IOException {
        try {
            // a new decoder reports malformed input
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException invalid) {
            throw new IOException(label + " is not valid UTF-8", invalid);
        }
    }
}
