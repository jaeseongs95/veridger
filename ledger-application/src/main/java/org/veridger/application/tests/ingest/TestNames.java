// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.VisibleText;

/**
 * The names of a manifest, by the rules that every producer of one follows ({@code adapters/contract/manifest-vectors.json}):
 * the name of a test or of a part of its result, and the name of a suite or of a variant.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class TestNames {

    /** The most bytes of UTF-8 of the name of a test or of a part. */
    public static final int MAX_BYTES = 512;
    /** The most characters of the name of a suite or of a variant. */
    public static final int MAX_LABEL = 64;

    /** The name of a test whose own name shows nothing. */
    static final String UNNAMED = "(unnamed test)";

    /** The form of the name of a suite or of a variant. */
    public static final String LABEL_FORMAT = "[A-Za-z0-9][A-Za-z0-9._-]{0," + (MAX_LABEL - 1) + "}";

    private static final Pattern LABEL = Pattern.compile(LABEL_FORMAT);
    /** How many hexadecimal digits of the SHA-256 of a long name stand at its end. */
    private static final int DIGEST_CHARS = 16;

    /** Whether {@code text} may not name a suite or a variant. */
    public static boolean isInvalidLabel(String text) {
        return !LABEL.matcher(text).matches();
    }

    /** Whether {@code name} is a name as a producer writes it: {@link #clean} would not change it. */
    public static boolean isClean(String name) {
        return Objects.equals(name, clean(name));
    }

    /**
     * The name that {@code raw} becomes: on one line, in Unicode NFC, without characters that a name may not hold and without
     * invisible edges. A name of more than {@value #MAX_BYTES} bytes keeps its start and ends with a digest of the whole, so two
     * long names stay two. A number of the ledger in a name stays, as hiding it could make two names one.
     */
    public static String clean(@Nullable String raw) {
        String oneBreak = raw == null ? null : raw.replace("\r\n", "\n");
        String name = VisibleText.clipped(oneBreak, false, Integer.MAX_VALUE);
        if (name == null) {
            return UNNAMED;
        }
        if (name.getBytes(StandardCharsets.UTF_8).length <= MAX_BYTES) {
            return name;
        }
        int room = MAX_BYTES - DIGEST_CHARS - 1;
        int end = 0;
        while (true) {
            int cp = name.codePointAt(end);
            room -= Character.toString(cp).getBytes(StandardCharsets.UTF_8).length;
            if (room < 0) {
                return name.substring(0, end) + "~" + Sha256.ofText(name).hex().substring(0, DIGEST_CHARS);
            }
            end += Character.charCount(cp);
        }
    }
}
