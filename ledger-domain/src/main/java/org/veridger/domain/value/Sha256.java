// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.attestation.Sha256Hex;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/** One SHA-256 digest as 64 lower-case hex characters (evidence, payload and file digests). */
public record Sha256(String hex) {

    private static final Pattern FORMAT = Pattern.compile("[0-9a-f]{64}");

    public Sha256(@Nullable String hex) {
        if (hex == null || !FORMAT.matcher(hex).matches()) {
            throw ValidationException.invalid("sha256", ValidationReason.MUST_BE_LOWER_CASE_HEX, "64");
        }
        this.hex = hex;
    }

    public static Sha256 of(@Nullable String hex) {
        return new Sha256(hex);
    }

    public static Sha256 ofBytes(byte[] bytes) {
        return new Sha256(Sha256Hex.of(bytes));
    }

    /** The digest of the bytes that {@code in} gives until its end, read piece by piece; the stream stays open. */
    public static Sha256 ofStream(InputStream in) throws IOException {
        String hex = Sha256Hex.stream(sink -> {
            byte[] piece = new byte[8192];
            for (int read = in.read(piece); read >= 0; read = in.read(piece)) {
                sink.update(piece, 0, read);
            }
        });
        return new Sha256(hex);
    }

    /**
     * The digest of the text in UTF-8. Half of a surrogate pair that stands alone has no form there and would be replaced, the
     * same way for every half; it counts with the three bytes of its code point, so that two texts never share a digest.
     */
    public static Sha256 ofText(String text) {
        if (StandardCharsets.UTF_8.newEncoder().canEncode(text)) {
            return ofBytes(text.getBytes(StandardCharsets.UTF_8));
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        text.codePoints().forEach(cp -> {
            if (cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE) {
                bytes.write(0xE0 | cp >> 12);
                bytes.write(0x80 | cp >> 6 & 0x3F);
                bytes.write(0x80 | cp & 0x3F);
            } else {
                bytes.writeBytes(Character.toString(cp).getBytes(StandardCharsets.UTF_8));
            }
        });
        return ofBytes(bytes.toByteArray());
    }
}
