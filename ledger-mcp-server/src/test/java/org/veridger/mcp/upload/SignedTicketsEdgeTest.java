// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * Unit tests covering every validation, decoding, signature, JSON deserialization, and expiry boundary branch of
 * {@link SignedTickets}.
 */
class SignedTicketsEdgeTest {

    private static final Instant NOW = Instant.ofEpochSecond(1_700_000_000L);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final JsonMapper json = JsonMapper.builder().build();

    private record SampleClaims(String subject, long expiresAt) {
    }

    @Test
    @DisplayName("open accepts valid unexpired tickets and rejects exact-expiry, past-expiry, and foreign-key tickets")
    void expiryAndKeyBoundaries() {
        SignedTickets issuer = new SignedTickets(clock, json);
        SignedTickets otherIssuer = new SignedTickets(clock, json);

        SampleClaims valid = new SampleClaims("author-1", NOW.getEpochSecond() + 1L);
        String validTicket = issuer.seal(valid);
        assertThat(issuer.open(validTicket, SampleClaims.class, SampleClaims::expiresAt)).contains(valid);
        assertThat(otherIssuer.open(validTicket, SampleClaims.class, SampleClaims::expiresAt)).isEmpty();

        SampleClaims atExactExpiry = new SampleClaims("author-1", NOW.getEpochSecond());
        assertThat(issuer.open(issuer.seal(atExactExpiry), SampleClaims.class, SampleClaims::expiresAt)).isEmpty();

        SampleClaims pastExpiry = new SampleClaims("author-1", NOW.getEpochSecond() - 10L);
        assertThat(issuer.open(issuer.seal(pastExpiry), SampleClaims.class, SampleClaims::expiresAt)).isEmpty();
    }

    @Test
    @DisplayName("open rejects null, oversized, malformed, non-base64, tampered, mismatched-JSON, and null-JSON tickets")
    void malformedAndTamperedTickets() {
        SignedTickets tickets = new SignedTickets(clock, json);
        String valid = tickets.seal(new SampleClaims("author-1", NOW.getEpochSecond() + 60L));
        int dot = valid.indexOf('.');
        String payloadPart = valid.substring(0, dot);
        String sigPart = valid.substring(dot + 1);
        String tamperedSig = ("A".equals(sigPart.substring(0, 1)) ? "B" : "A") + sigPart.substring(1);

        assertThat(tickets.open(null, SampleClaims.class, SampleClaims::expiresAt)).isEmpty();
        assertThat(tickets.open("a".repeat(2049), SampleClaims.class, SampleClaims::expiresAt)).isEmpty();
        assertThat(tickets.open("no-dot-separator", SampleClaims.class, SampleClaims::expiresAt)).isEmpty();
        assertThat(tickets.open("." + sigPart, SampleClaims.class, SampleClaims::expiresAt)).isEmpty();
        assertThat(tickets.open("!!!invalid-base64!!!." + sigPart, SampleClaims.class, SampleClaims::expiresAt))
                .isEmpty();
        assertThat(tickets.open(payloadPart + ".!!!invalid-base64!!!", SampleClaims.class, SampleClaims::expiresAt))
                .isEmpty();
        assertThat(tickets.open(payloadPart + "." + tamperedSig, SampleClaims.class, SampleClaims::expiresAt))
                .isEmpty();

        // Validly signed JSON string that fails deserialization into SampleClaims (JacksonException path)
        String wrongShape = tickets.seal("not-a-claims-object");
        assertThat(tickets.open(wrongShape, SampleClaims.class, SampleClaims::expiresAt)).isEmpty();

        // Validly signed JSON null literal (claims == null branch)
        String nullPayload = tickets.seal(null);
        assertThat(tickets.open(nullPayload, SampleClaims.class, SampleClaims::expiresAt)).isEmpty();
    }

    @Test
    @DisplayName("open takes a ticket only in the canonical base64url text that seal writes: a padded part or a last "
            + "character with other stray bits names the same bytes and is still refused")
    void onlyTheCanonicalTextOfATicketOpens() {
        SignedTickets tickets = new SignedTickets(clock, json);
        SampleClaims claims = new SampleClaims("author-1", NOW.getEpochSecond() + 60L);
        String valid = tickets.seal(claims);
        int dot = valid.indexOf('.');
        String payloadPart = valid.substring(0, dot);
        String sigPart = valid.substring(dot + 1);
        assertThat(tickets.open(valid, SampleClaims.class, SampleClaims::expiresAt)).contains(claims);

        // an HMAC-SHA-256 signature is 32 bytes: 43 characters whose last one carries two stray bits
        assertThat(sigPart).hasSize(43);
        for (String variant : variants(sigPart)) {
            assertThat(java.util.Base64.getUrlDecoder().decode(variant))
                    .as("the variant %s names the same bytes", variant)
                    .isEqualTo(java.util.Base64.getUrlDecoder().decode(sigPart));
            assertThat(tickets.open(payloadPart + "." + variant, SampleClaims.class, SampleClaims::expiresAt))
                    .as("signature %s", variant).isEmpty();
        }
        for (String variant : variants(payloadPart)) {
            assertThat(tickets.open(variant + "." + sigPart, SampleClaims.class, SampleClaims::expiresAt))
                    .as("payload %s", variant).isEmpty();
        }
    }

    /** Other texts of the same bytes: with padding, and with the stray bits of the last character set otherwise. */
    private static java.util.List<String> variants(String canonical) {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        int rest = canonical.length() % 4;
        if (rest == 0) {
            return java.util.List.of();
        }
        char last = canonical.charAt(canonical.length() - 1);
        char stray = alphabet.charAt(alphabet.indexOf(last) ^ 1);
        return java.util.List.of(canonical + "=".repeat(4 - rest),
                canonical.substring(0, canonical.length() - 1) + stray);
    }
}
