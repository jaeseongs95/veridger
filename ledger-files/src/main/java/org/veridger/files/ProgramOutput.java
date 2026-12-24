// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** Reads what another program wrote, as text. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ProgramOutput {

    /** The encoding of the system, in which the tools of Windows write their messages. */
    private static final Charset SYSTEM_ENCODING =
            Charset.forName(System.getProperty("native.encoding", StandardCharsets.UTF_8.name()));

    /** The bytes as UTF-8, or in the encoding of the system when they are no UTF-8. The bytes may end within a character. */
    public static String text(byte[] output) {
        CharBuffer text = CharBuffer.allocate(output.length);
        boolean utf8 = !StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(output), text, false).isError();
        return utf8 ? text.flip().toString() : SYSTEM_ENCODING.decode(ByteBuffer.wrap(output)).toString();
    }
}
