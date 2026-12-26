// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.CreatedCursor;
import org.veridger.application.oauth.CreatedPosition;

/**
 * GRX-04: the cursors of the grants list and of the OAuth console lists. A cursor names the place of the next page in the order
 * it was made for and reads back as that place; any other text (the plain author that earlier versions used, a damaged text,
 * the cursor of another order) is no place, so the list starts at its first page instead of refusing the link.
 */
@VeridgerKind("UNIT")
class ListCursorTest {

    private static final Instant AT = Instant.parse("2026-12-01T10:15:30.123456Z");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1044")
    @Test
    @DisplayName("GRX-04: a cursor of the grants list reads back as the place it was made of, in its own order only")
    void grx04_sessionCursorRoundTrip() {
        SessionListKey byAlias = new SessionListKey("review team é", null, "claude:s1");
        SessionListKey byTime = new SessionListKey(null, AT, "codex:s2");
        SessionListKey without = new SessionListKey(null, null, "gemini:s3");

        String alias = SessionCursor.encode(SessionListSort.ALIAS, byAlias);
        assertThat(alias).startsWith("s2.").doesNotContain("claude", "=", "+", "/");
        assertThat(SessionCursor.decode(alias, SessionListSort.ALIAS)).contains(byAlias);
        assertThat(SessionCursor.decode(SessionCursor.encode(SessionListSort.RECENT, byTime), SessionListSort.RECENT)).contains(byTime);
        assertThat(SessionCursor.decode(SessionCursor.encode(SessionListSort.EXPIRY, byTime), SessionListSort.EXPIRY)).contains(byTime);
        assertThat(SessionCursor.decode(SessionCursor.encode(SessionListSort.EXPIRY, without), SessionListSort.EXPIRY))
                .as("the part of the sessions without a value").contains(without);

        assertThat(SessionCursor.decode(alias, SessionListSort.RECENT)).as("the cursor of another order").isEmpty();
        assertThat(SessionCursor.decode(SessionCursor.encode(SessionListSort.RECENT, byTime), SessionListSort.EXPIRY)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1043")
    @ParameterizedTest
    @ValueSource(strings = {"", "claude:s1", "s2.", "s2.!!!", "s1.QUxJQVMKdGEKYQ", "ALIAS\nta\nclaude:s1"})
    @DisplayName("GRX-04: a text that is not a cursor of the grants list (the author earlier versions used, damaged text, another prefix) starts at the first page")
    void grx04_otherTextsAreNoPlace(String text) {
        for (SessionListSort sort : SessionListSort.values()) {
            assertThat(SessionCursor.decode(text, sort)).as(sort.name()).isEmpty();
        }
        assertThat(SessionCursor.decode(null, SessionListSort.ALIAS)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1042")
    @ParameterizedTest
    @ValueSource(strings = {"ALIAS", "ALIAS\nta", "ALIAS\n\nclaude:s1", "ALIAS\nta\n", "ALIAS\nia\nclaude:s1",
        "RECENT\nta\nclaude:s1", "RECENT\nnx\nclaude:s1", "RECENT\nnot-a-time\nclaude:s1", "RECENT\niyesterday\nclaude:s1",
        "EXPIRY\n\nclaude:s1"})
    @DisplayName("GRX-04: a cursor whose parts do not fit its order (no value, no author, a value of another kind, a time that is no time) starts at the first page")
    void grx04_damagedPartsAreNoPlace(String plain) {
        String cursor = "s2." + Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
        String sort = plain.contains("\n") ? plain.substring(0, plain.indexOf('\n')) : plain;

        assertThat(SessionCursor.decode(cursor, SessionListSort.valueOf(sort))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1041")
    @Test
    @DisplayName("GRX-04: a cursor of an OAuth console list reads back as the creation time and the id it was made of; no place makes no cursor, and any other text starts at the first page")
    void grx04_createdCursor() {
        CreatedPosition key = new CreatedPosition(AT, "oc_1");
        String cursor = CreatedCursor.encode(key);

        assertThat(cursor).startsWith("c1.").doesNotContain("oc_1");
        assertThat(CreatedCursor.decode(cursor)).contains(key);
        assertThat(CreatedCursor.encode(null)).isNull();
        for (@Nullable String other : new @Nullable String[] {null, "", "oc_1", "c1.", "c1.!!!", cursorOf("no time\noc_1"),
            cursorOf(AT.toString()), cursorOf(AT + "\n"), "c2." + cursor.substring(3)}) {
            assertThat(CreatedCursor.decode(other)).as(String.valueOf(other)).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8034")
    @Test
    @DisplayName("a cursor that holds bytes that are not UTF-8 is damaged and starts at the first page, not at a place with replaced characters")
    void bytesThatAreNoTextAreNoPlace() {
        String created = AT + "\noc_1";
        String session = "ALIAS\ntteam\nclaude:s1";
        assertThat(CreatedCursor.decode("c1." + damagedEnd(created))).isEmpty();
        assertThat(SessionCursor.decode("s2." + damagedEnd(session), SessionListSort.ALIAS)).isEmpty();
    }

    /** The text in Base64 with a last byte that starts a character of UTF-8 and is not followed by the rest of it. */
    private static String damagedEnd(String plain) {
        byte[] bytes = Arrays.copyOf(plain.getBytes(StandardCharsets.UTF_8), plain.length() + 1);
        bytes[plain.length()] = (byte) 0xC3;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String cursorOf(String plain) {
        return "c1." + Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
    }
}
