// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.security.SecureRandom;
import org.veridger.application.support.TestBeans;
import org.veridger.database.repository.OAuthSettingRepository;
import org.veridger.database.repository.OwnerAuditQueryRepository;
import org.veridger.application.admin.OwnerAuditWriter;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.oauth.OAuthAdminService.ConnectionFilter;
import org.veridger.application.oauth.OAuthAdminService.ConsolePage;
import org.veridger.database.repository.CreatedKey;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthClientRepository.ClientRow;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.database.repository.OAuthTokenRepository.FamilyFilter;
import org.veridger.domain.model.OAuthClient;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import tools.jackson.databind.json.JsonMapper;

/** The reads of the OAuth console: the pages of clients, the clients of a page of connections and their counts. */
@VeridgerKind("UNIT")
class OAuthAdminReadsTest {

    private static final Instant NOW = Instant.parse("2026-12-07T09:00:00Z");

    private final OAuthClientRepository clients = mock(OAuthClientRepository.class);
    private final OAuthTokenRepository tokens = mock(OAuthTokenRepository.class);
    private final OAuthAdminService service = TestBeans.assemble(OAuthAdminService.class, List.of(clients, tokens,
            JsonMapper.builder().build(), mock(OwnerAuditWriter.class), Clock.fixed(NOW, ZoneOffset.UTC),
            mock(OAuthSettingRepository.class), mock(OwnerAuditQueryRepository.class), new SecureRandom()));

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0988")
    @Test
    @DisplayName("FUP-26: a page of clients reads one row more than it shows; the page after starts after the creation time "
            + "and id of its last client, the last page has none, and the counts are those of the whole list")
    void fup26_clientPageKnowsTheNextPage() {
        ClientRow first = row("oc_1", 10);
        ClientRow second = row("oc_2", 20);
        ClientRow third = row("oc_3", 30);
        when(clients.page(true, new CreatedKey(NOW, "oc_0"), 3)).thenReturn(List.of(first, second, third));
        when(clients.page(false, null, 3)).thenReturn(List.of(first, second));
        when(clients.totals()).thenReturn(new OAuthClientRepository.Totals(6, 4));

        ConsolePage<OAuthClient> more = service.clientPage(true, new CreatedPosition(NOW, "oc_0"), 2);
        assertThat(more.rows()).extracting(OAuthClient::clientId).containsExactly("oc_1", "oc_2");
        assertThat(more.rows().getFirst().redirectUris()).containsExactly("https://ok.example/cb");
        assertThat(more.next()).isEqualTo(new CreatedPosition(second.createdAt(), "oc_2"));
        assertThat(more.total()).isEqualTo(6);
        assertThat(more.live()).isEqualTo(4);
        ConsolePage<OAuthClient> last = service.clientPage(false, null, 2);
        assertThat(last.rows()).extracting(OAuthClient::clientId).containsExactly("oc_1", "oc_2");
        assertThat(last.next()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8041")
    @Test
    @DisplayName("a page of clients or connections holds at least one row and at most 100, whatever its caller asks for")
    void pagesAreBounded() {
        when(clients.totals()).thenReturn(new OAuthClientRepository.Totals(0, 0));
        when(tokens.familyTotals(NOW)).thenReturn(new OAuthClientRepository.Totals(0, 0));
        ConnectionFilter filter = new ConnectionFilter(true, null, null, null, null);
        FamilyFilter stored = new FamilyFilter(true, null, null, null, null);
        for (int asked : new int[] {Integer.MAX_VALUE, 101, 0, Integer.MIN_VALUE}) {
            service.clientPage(true, null, asked);
            service.familyPage(true, null, asked);
            service.familyPageFiltered(filter, null, asked);
        }

        // one row more than the page is read, to know whether another page follows
        for (int read : new int[] {101, 2}) {
            verify(clients, times(2)).page(true, null, read);
            verify(tokens, times(2)).familyPage(true, NOW, null, read);
            verify(tokens, times(2)).familyPageFiltered(stored, NOW, null, read);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0989")
    @Test
    @DisplayName("FUP-26: the clients of a page of connections are read once each, by id; the live connections are counted "
            + "per client now; a client id is read without the spaces around it; every connection is listed in order")
    void fup26_clientsOfConnections() {
        when(clients.findByClientIds(List.of("oc_1", "oc_2"))).thenReturn(List.of(row("oc_2", 20), row("oc_1", 10)));
        when(tokens.countLiveFamiliesByClient(List.of("oc_1"), NOW)).thenReturn(Map.of("oc_1", 2L));
        when(clients.findByClientId("oc_1")).thenReturn(Optional.of(row("oc_1", 10)));
        OAuthTokenFamily family = new OAuthTokenFamily("f1", "oc_1", AuthorId.of("oauth:f1"), "https://mcp.example.test/mcp",
                "mcp:tools", "passkey:owner", NOW, NOW, NOW.plusSeconds(60), null, null, null);
        when(tokens.findAllFamiliesOrdered()).thenReturn(List.of(family));

        assertThat(service.clientsOf(List.of("oc_1", "oc_2", "oc_1"))).containsOnlyKeys("oc_2", "oc_1")
                .satisfies(found -> assertThat(found.get("oc_1").clientName()).isEqualTo("Client oc_1"));
        assertThat(service.liveFamilyCounts(List.of("oc_1"))).containsExactly(Map.entry("oc_1", 2L));
        assertThat(service.findClient(" oc_1 ")).map(OAuthClient::clientId).contains("oc_1");
        assertThat(service.listFamilies()).containsExactly(family);
        verify(clients).findByClientIds(List.of("oc_1", "oc_2"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0987")
    @Test
    @DisplayName("FUP-26: a blank client id never reaches the repository")
    void fup26_blankClientIdReadsNothing() {
        OAuthClientRepository untouched = mock(OAuthClientRepository.class);
        OAuthAdminService reads = TestBeans.assemble(OAuthAdminService.class, List.of(untouched, tokens, mock(LedgerJson.class),
                mock(OwnerAuditWriter.class), Clock.fixed(NOW, ZoneOffset.UTC), mock(OAuthSettingRepository.class),
                mock(OwnerAuditQueryRepository.class), new SecureRandom()));

        assertThat(reads.findClient(null)).isEmpty();
        assertThat(reads.findClient("  ")).isEmpty();
        verifyNoInteractions(untouched);
    }

    private static ClientRow row(String id, long secondsAgo) {
        return new ClientRow(id, null, "Client " + id, JsonDocument.of("[\"https://ok.example/cb\"]"),
                OAuthRegistrationKind.MANUAL, OAuthClientAuthMethod.NONE, NOW.minusSeconds(secondsAgo), "passkey:owner",
                null, null);
    }
}
