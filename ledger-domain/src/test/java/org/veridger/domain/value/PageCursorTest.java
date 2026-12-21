// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.Expect;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/** DOM-031: the cursor of a page of a list. */
class PageCursorTest {

    @DisplayName("DOM-031: cursors round trip and detect damage")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.ValuesTest.dom031_cursorsRoundTripAndDetectDamage()")
    void dom031_cursorsRoundTripAndDetectDamage() {
        PageCursor cursor = new PageCursor(PageCursor.Kind.ISSUES, "2026-11-05T10:00:00Z", "E2E-I-0042");
        String token = cursor.encode();
        assertThat(PageCursor.decode(token, PageCursor.Kind.ISSUES)).isEqualTo(cursor);
        assertThat(token).doesNotContain("E2E-I").doesNotContain("ISSUES");
        PageCursor noKey = new PageCursor(PageCursor.Kind.HISTORY, null, "17");
        assertThat(PageCursor.decode(noKey.encode(), PageCursor.Kind.HISTORY)).isEqualTo(noKey);
        Expect.assertInvalid(() -> PageCursor.decode(token, PageCursor.Kind.TASKS));
        Expect.assertInvalid(() -> PageCursor.decode("%%%not-base64%%%", PageCursor.Kind.ISSUES));
        Expect.assertInvalid(() -> PageCursor.decode(token.substring(0, token.length() - 3), PageCursor.Kind.ISSUES));
        Expect.assertInvalid(() -> PageCursor.decode(token.substring(0, 5) + "x" + token.substring(6),
                PageCursor.Kind.ISSUES));
        Expect.assertInvalid(() -> PageCursor.decode("", PageCursor.Kind.ISSUES));
        Expect.assertInvalid(() -> PageCursor.decode(null, PageCursor.Kind.ISSUES));
        Expect.assertInvalid(() -> new PageCursor(PageCursor.Kind.ISSUES, "a\nb", "x"));
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.value.PageCursorAndStorageKeyTest.pageCursorBoundariesAndFailurePaths()")
    @DisplayName("DOM-PC-01 PageCursor validates construction, round-trips null and non-null sort keys, and rejects damaged/wrong-kind tokens")
    void pageCursorBoundariesAndFailurePaths() {
        PageCursor withSort = new PageCursor(PageCursor.Kind.ISSUES, "2026-11-27T00:00:00Z", "ISS-001");
        String encoded = withSort.encode();
        assertThat(PageCursor.decode(encoded, PageCursor.Kind.ISSUES)).isEqualTo(withSort);

        PageCursor withoutSort = new PageCursor(PageCursor.Kind.TASKS, null, "TSK-001");
        assertThat(PageCursor.decode(withoutSort.encode(), PageCursor.Kind.TASKS)).isEqualTo(withoutSort);

        // Construction failures
        assertThatThrownBy(() -> new PageCursor(null, "k", "id"))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> new PageCursor(PageCursor.Kind.ISSUES, "k", null))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> new PageCursor(PageCursor.Kind.ISSUES, "k", ""))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> new PageCursor(PageCursor.Kind.ISSUES, "k", "a\nb"))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> new PageCursor(PageCursor.Kind.ISSUES, "k\n2", "id"))
                .isInstanceOf(ValidationException.class);

        // Decode failures
        assertThatThrownBy(() -> PageCursor.decode(null, PageCursor.Kind.ISSUES))
                .isInstanceOf(ValidationException.class)
                .extracting(e -> ((ValidationException) e).issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED);
        assertThatThrownBy(() -> PageCursor.decode("nodot", PageCursor.Kind.ISSUES))
                .isInstanceOf(ValidationException.class)
                .extracting(e -> ((ValidationException) e).issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED);
        assertThatThrownBy(() -> PageCursor.decode(".12345678", PageCursor.Kind.ISSUES))
                .isInstanceOf(ValidationException.class)
                .extracting(e -> ((ValidationException) e).issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED);
        assertThatThrownBy(() -> PageCursor.decode("!!!invalid-base64!!!.12345678", PageCursor.Kind.ISSUES))
                .isInstanceOf(ValidationException.class)
                .extracting(e -> ((ValidationException) e).issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED);
        assertThatThrownBy(() -> PageCursor.decode(encoded.substring(0, encoded.length() - 1) + "0", PageCursor.Kind.ISSUES))
                .isInstanceOf(ValidationException.class)
                .extracting(e -> ((ValidationException) e).issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED);
        assertThatThrownBy(() -> PageCursor.decode(encoded, PageCursor.Kind.SPECS))
                .isInstanceOf(ValidationException.class)
                .extracting(e -> ((ValidationException) e).issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_OTHER_LIST);

        // Valid checksum but malformed internal newline counts / unknown kind
        for (String badPayload : new String[] { "ISSUES", "ISSUES\nonlyone", "ISSUES\na\nb\nc", "UNKNOWN\ns\nid" }) {
            String token = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(badPayload.getBytes(StandardCharsets.UTF_8))
                    + "." + Sha256.ofText(badPayload).hex().substring(0, 8);
            assertThatThrownBy(() -> PageCursor.decode(token, PageCursor.Kind.ISSUES))
                    .isInstanceOf(ValidationException.class)
                    .extracting(e -> ((ValidationException) e).issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED);
        }
    }
}
