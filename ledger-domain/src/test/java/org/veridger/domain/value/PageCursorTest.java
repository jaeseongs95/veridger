// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;

/** DOM-031: the cursor of a page of a list. */
@VeridgerKind("UNIT")
class PageCursorTest {

    /** What a cursor is made of, as a caller may give it. */
    private record Position(PageCursor.@Nullable Kind kind, String sortKey, @Nullable String id) {
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2103")
    @DisplayName("DOM-PC-01 PageCursor validates construction, round-trips null and non-null sort keys, and rejects damaged/wrong-kind tokens")
    void pageCursorBoundariesAndFailurePaths() {
        PageCursor withSort = new PageCursor(PageCursor.Kind.ISSUES, "2026-11-27T00:00:00Z", "ISS-001");
        String encoded = withSort.encode();
        assertThat(PageCursor.decode(encoded, PageCursor.Kind.ISSUES)).isEqualTo(withSort);
        assertThat(encoded).as("the position is not readable").doesNotContain("ISS-001").doesNotContain("ISSUES");

        PageCursor withoutSort = new PageCursor(PageCursor.Kind.TASKS, null, "TSK-001");
        assertThat(PageCursor.decode(withoutSort.encode(), PageCursor.Kind.TASKS)).isEqualTo(withoutSort);

        // Construction failures
        for (Position refused : List.of(new Position(null, "k", "id"),
                new Position(PageCursor.Kind.ISSUES, "k", null),
                new Position(PageCursor.Kind.ISSUES, "k", ""),
                new Position(PageCursor.Kind.ISSUES, "k", "a\nb"),
                new Position(PageCursor.Kind.ISSUES, "k\n2", "id"))) {
            assertThatThrownBy(() -> new PageCursor(refused.kind(), refused.sortKey(), refused.id())).as("%s", refused)
                    .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues()).containsExactly(
                            new ValidationIssue("cursor", ValidationReason.NOT_A_VALID_POSITION, List.of())));
        }

        // Decode failures
        for (String refused : new @Nullable String[] {null, "nodot", ".12345678", "!!!invalid-base64!!!.12345678",
                encoded.substring(0, encoded.length() - 1) + "0", encoded.substring(0, encoded.length() - 3)}) {
            assertThatThrownBy(() -> PageCursor.decode(refused, PageCursor.Kind.ISSUES)).as("%s", refused)
                    .isInstanceOf(ValidationException.class)
                    .extracting(e -> ((ValidationException) e).issues().getFirst().reason())
                    .isEqualTo(refused == null ? ValidationReason.REQUIRED : ValidationReason.CURSOR_DAMAGED);
        }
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8070")
    @Test
    @DisplayName("a cursor whose bytes are not UTF-8 is damaged, also when its checksum is that of the text with replacement characters")
    void aCursorThatIsNotUtf8IsDamaged() {
        byte[] payload = "ISSUES\nkey\nid?".getBytes(StandardCharsets.UTF_8);
        payload[payload.length - 1] = (byte) 0xFF;
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(payload)
                + "." + Sha256.ofText("ISSUES\nkey\nid\uFFFD").hex().substring(0, 8);

        assertThatThrownBy(() -> PageCursor.decode(token, PageCursor.Kind.ISSUES))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues()).containsExactly(
                        new ValidationIssue("cursor", ValidationReason.CURSOR_DAMAGED, List.of())));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8071")
    @Test
    @DisplayName("the position of a stored row of an older version is kept as it is: a control character in it is no damage")
    void thePositionOfAnOldRowIsKept() {
        PageCursor old = new PageCursor(PageCursor.Kind.SEARCH, "a\rb\u202Ec", "id\u202E");
        assertThat(PageCursor.decode(old.encode(), PageCursor.Kind.SEARCH)).isEqualTo(old);
    }
}
