// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.LedgerIdConfiguration;
import tools.jackson.databind.json.JsonMapper;

/**
 * Unit tests covering every validation, decoding, signature, JSON deserialization, and expiry boundary branch of
 * {@link SignedTickets}.
 */
@VeridgerKind("UNIT")
class SignedTicketsEdgeTest {

    private static final Instant NOW = Instant.ofEpochSecond(1_700_000_000L);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final JsonMapper json = JsonMapper.builder().build();

    /** The JSON of these claims is no multiple of three bytes, so its base64url text has other texts of the same bytes. */
    private record SampleClaims(long expires) {
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6776")
    @Test
    @DisplayName("open accepts valid unexpired tickets and rejects exact-expiry, past-expiry, and foreign-key tickets")
    void expiryAndKeyBoundaries() {
        SignedTickets issuer = new SignedTickets(clock, json, new SecureRandom());
        SignedTickets otherIssuer = new SignedTickets(clock, json, new SecureRandom());

        SampleClaims valid = new SampleClaims(NOW.getEpochSecond() + 1L);
        String validTicket = issuer.seal(valid);
        assertThat(issuer.open(validTicket, SampleClaims.class, SampleClaims::expires)).contains(valid);
        assertThat(otherIssuer.open(validTicket, SampleClaims.class, SampleClaims::expires)).isEmpty();

        SampleClaims atExactExpiry = new SampleClaims(NOW.getEpochSecond());
        assertThat(issuer.open(issuer.seal(atExactExpiry), SampleClaims.class, SampleClaims::expires)).isEmpty();

        SampleClaims pastExpiry = new SampleClaims(NOW.getEpochSecond() - 10L);
        assertThat(issuer.open(issuer.seal(pastExpiry), SampleClaims.class, SampleClaims::expires)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6777")
    @Test
    @DisplayName("open rejects null, oversized, malformed, non-base64, tampered, and mismatched-JSON tickets")
    void malformedAndTamperedTickets() {
        SignedTickets tickets = new SignedTickets(clock, json, new SecureRandom());
        String valid = tickets.seal(new SampleClaims(NOW.getEpochSecond() + 60L));
        int dot = valid.indexOf('.');
        String payloadPart = valid.substring(0, dot);
        String sigPart = valid.substring(dot + 1);
        String tamperedSig = ("A".equals(sigPart.substring(0, 1)) ? "B" : "A") + sigPart.substring(1);

        assertThat(tickets.open(null, SampleClaims.class, SampleClaims::expires)).isEmpty();
        assertThat(tickets.open("a".repeat(2049), SampleClaims.class, SampleClaims::expires)).isEmpty();
        assertThat(tickets.open("no-dot-separator", SampleClaims.class, SampleClaims::expires)).isEmpty();
        assertThat(tickets.open("." + sigPart, SampleClaims.class, SampleClaims::expires)).isEmpty();
        assertThat(tickets.open("!!!invalid-base64!!!." + sigPart, SampleClaims.class, SampleClaims::expires))
                .isEmpty();
        assertThat(tickets.open(payloadPart + ".!!!invalid-base64!!!", SampleClaims.class, SampleClaims::expires))
                .isEmpty();
        assertThat(tickets.open(payloadPart + "." + tamperedSig, SampleClaims.class, SampleClaims::expires))
                .isEmpty();

        // Validly signed JSON string that fails deserialization into SampleClaims (JacksonException path)
        String wrongShape = tickets.seal("not-a-claims-object");
        assertThat(tickets.open(wrongShape, SampleClaims.class, SampleClaims::expires)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6918")
    @Test
    @DisplayName("open takes a ticket only in the canonical base64url text that seal writes: a padded part or a last "
            + "character with other stray bits names the same bytes and is still refused")
    void onlyTheCanonicalTextOfATicketOpens() {
        SignedTickets tickets = new SignedTickets(clock, json, new SecureRandom());
        SampleClaims claims = new SampleClaims(NOW.getEpochSecond() + 60L);
        String valid = tickets.seal(claims);
        int dot = valid.indexOf('.');
        String payloadPart = valid.substring(0, dot);
        String sigPart = valid.substring(dot + 1);
        assertThat(tickets.open(valid, SampleClaims.class, SampleClaims::expires)).contains(claims);

        // an HMAC-SHA-256 signature is 32 bytes: 43 characters whose last one carries two stray bits
        assertThat(sigPart).hasSize(43);
        for (String variant : variants(sigPart)) {
            assertThat(java.util.Base64.getUrlDecoder().decode(variant))
                    .as("the variant %s names the same bytes", variant)
                    .isEqualTo(java.util.Base64.getUrlDecoder().decode(sigPart));
            assertThat(tickets.open(payloadPart + "." + variant, SampleClaims.class, SampleClaims::expires))
                    .as("signature %s", variant).isEmpty();
        }
        for (String variant : variants(payloadPart)) {
            assertThat(tickets.open(variant + "." + sigPart, SampleClaims.class, SampleClaims::expires))
                    .as("payload %s", variant).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8725")
    @Test
    @DisplayName("every kind of ticket has a key of its own: the beans of the context share one random source, and a ticket of "
            + "one kind, or of another instance of its kind, never opens")
    void theContextGivesEveryKindOfTicketItsOwnKey() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources()
                    .addFirst(new MapPropertySource("test", Map.of("ledger.attachments.directory", "unused")));
            context.registerBean(Clock.class, () -> clock);
            context.registerBean(JsonMapper.class, () -> json);
            context.registerBean(LedgerIdConfiguration.RANDOM, SecureRandom.class, () -> new SecureRandom());
            context.register(AttachmentUploadTickets.class, AttachmentDownloadTickets.class, TestIngestTickets.class);
            context.refresh();
            AttachmentUploadTickets uploads = context.getBean(AttachmentUploadTickets.class);
            AttachmentDownloadTickets downloads = context.getBean(AttachmentDownloadTickets.class);
            TestIngestTickets ingests = context.getBean(TestIngestTickets.class);
            String upload = uploads.issue("codex:a", "att", "up", 1L, "sha", NOW).value();
            String download = downloads.issue("codex:a", "att", 0).value();
            String ingest = ingests.issue("codex:a", "ing", 1L, "sha", NOW.plusSeconds(60)).value();

            assertThat(List.of(uploads.verify(download), uploads.verify(ingest), downloads.verify(upload),
                    downloads.verify(ingest), ingests.verify(upload), ingests.verify(download)))
                    .allMatch(Optional::isEmpty);
            // the same kind with the same beans makes another key: the purpose of the claims alone does not part the kinds
            SecureRandom random = context.getBean(SecureRandom.class);
            assertThat(new AttachmentUploadTickets(clock, json, random).verify(upload)).isEmpty();
            assertThat(new AttachmentDownloadTickets(clock, json, random).verify(download)).isEmpty();
            assertThat(new TestIngestTickets(clock, json, random).verify(ingest)).isEmpty();
            assertThat(uploads.verify(upload)).isPresent();
            assertThat(downloads.verify(download)).isPresent();
            assertThat(ingests.verify(ingest)).isPresent();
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
