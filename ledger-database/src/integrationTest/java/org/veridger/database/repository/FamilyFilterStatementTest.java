// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.OAuthClientRepository.ClientRow;
import org.veridger.database.repository.OAuthTokenRepository.FamilyFilter;
import org.veridger.database.support.LedgerDataJdbcTest;
import org.veridger.database.support.RecordingDataSource;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.testplatform.database.StoredRows;

/** The connections of one client and the usable connections are read by fixed conditions an index can narrow. */
@VeridgerKind("INT")
@LedgerDataJdbcTest
@RequiredArgsConstructor
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
class FamilyFilterStatementTest {

    private static final Instant MADE = Instant.parse("2099-07-01T00:00:00Z");
    private static final Instant NOW = Instant.parse("2099-07-02T00:00:00Z");

    private final RecordingDataSource spy;
    private final OAuthClientRepository clients;
    private final OAuthTokenRepository tokens;

    private void client(String id) {
        clients.insert(new ClientRow(id, null, "Console " + id, JsonDocument.of("[\"http://127.0.0.1:8080/cb\"]"),
                OAuthRegistrationKind.MANUAL, OAuthClientAuthMethod.NONE, MADE, "passkey:owner", null, null));
    }

    private void family(String id, String client, Instant created, @Nullable Instant revoked) {
        tokens.insertFamily(new OAuthTokenFamily(id, client, AuthorId.of("oauth:" + client), "https://mcp.example.test/mcp",
                "mcp:tools", "passkey:owner", created, created, NOW.plusSeconds(3600), revoked,
                revoked == null ? null : "passkey:owner", revoked == null ? null : OAuthRevocationReason.OWNER_REVOKED));
    }

    private static List<String> ids(List<OAuthTokenFamily> families) {
        return families.stream().map(OAuthTokenFamily::familyId).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10659")
    @Test
    @DisplayName("the connections of one client, all or usable, are paged and counted in their order")
    void theFamiliesOfOneClient() {
        String stem = "ff-" + UUID.randomUUID().toString().substring(0, 8);
        client(stem + "-a");
        client(stem + "-b");
        family(stem + "-1", stem + "-a", MADE.plusSeconds(3), null);
        family(stem + "-2", stem + "-a", MADE.plusSeconds(2), MADE.plusSeconds(10));
        family(stem + "-3", stem + "-a", MADE.plusSeconds(1), null);
        family(stem + "-4", stem + "-b", MADE.plusSeconds(4), null);
        FamilyFilter all = new FamilyFilter(false, stem + "-a", null, null, null);
        FamilyFilter live = new FamilyFilter(true, stem + "-a", null, null, null);

        assertThat(ids(tokens.familyPageFiltered(all, NOW, null, 10))).containsExactly(stem + "-1", stem + "-2", stem + "-3");
        assertThat(ids(tokens.familyPageFiltered(live, NOW, null, 10))).containsExactly(stem + "-1", stem + "-3");
        assertThat(ids(tokens.familyPageFiltered(all, NOW, new CreatedKey(MADE.plusSeconds(3), stem + "-1"), 1)))
                .containsExactly(stem + "-2");
        assertThat(ids(tokens.familyPageFiltered(live, NOW, new CreatedKey(MADE.plusSeconds(3), stem + "-1"), 10)))
                .containsExactly(stem + "-3");
        assertThat(tokens.countFamiliesFiltered(all, NOW)).isEqualTo(3);
        assertThat(tokens.countFamiliesFiltered(live, NOW)).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10660")
    @Test
    @DisplayName("no statement of the connections switches the client or the usable condition off by a parameter")
    void noSwitchedOffIndexCondition() {
        spy.clear();
        tokens.familyPageFiltered(new FamilyFilter(true, "ff-none", null, null, null), NOW, null, 10);
        tokens.countFamiliesFiltered(new FamilyFilter(false, "ff-none", null, null, null), NOW);
        assertThat(spy.statements()).hasSize(2).allSatisfy(statement -> assertThat(statement)
                .contains("AND f.client_id = ?").doesNotContain("OR f.client_id", "? = 0 OR (f.revoked_at"));

        spy.clear();
        tokens.familyPage(true, NOW, null, 10);
        assertThat(spy.statements()).singleElement().satisfies(statement -> assertThat(statement)
                .contains("AND f.revoked_at IS NULL AND f.expires_at > ?").doesNotContain("f.client_id = ?", "f.created_at < ?"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10667")
    @Test
    @DisplayName("every choice of the author, project and refresh filters has statements with exactly its conditions and no "
            + "condition that a parameter switches off")
    void onlyTheAskedRareConditionsAreInTheStatements() {
        boolean[] either = {false, true};
        for (boolean ofAuthor : either) {
            for (boolean ofProject : either) {
                for (boolean refreshedSince : either) {
                    FamilyFilter filter = new FamilyFilter(false, null, ofAuthor ? "oauth:ff-none" : null,
                            ofProject ? "FF_NONE" : null, refreshedSince ? MADE : null);
                    spy.clear();
                    tokens.familyPageFiltered(filter, NOW, null, 10);
                    tokens.familyPageFiltered(filter, NOW, new CreatedKey(MADE, "ff-none"), 10);
                    tokens.countFamiliesFiltered(filter, NOW);

                    assertThat(spy.statements()).as("%s", filter).hasSize(3).allSatisfy(statement -> {
                        assertThat(statement).doesNotContain("? = ''", "? = 0 OR");
                        assertThat(statement.contains("f.author_id = ?")).isEqualTo(ofAuthor);
                        assertThat(statement.contains("FROM session_grant")).isEqualTo(ofProject);
                        assertThat(statement.contains("f.refreshed_at >= ?")).isEqualTo(refreshedSince);
                    });
                }
            }
        }
    }
}
