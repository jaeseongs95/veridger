// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.FullAdminTest;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.oauth.OAuthKeyAdminService;
import org.veridger.application.oauth.OAuthSettingService;
import org.veridger.application.oauth.OAuthSettingService.UpdateSettingCommand;
import org.veridger.application.oauth.OAuthSettingService.YamlCeiling;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.TestOwners;
import org.veridger.testplatform.database.StoredRows;
import org.veridger.testplatform.database.TestSql;

/**
 * The OAuth part of the management API: clients, connections, signing keys and the stored settings, asked by the signed-in owner.
 * Who may ask is the concern of every route ({@link EveryRouteTest}); the rules of the services have tests of their own.
 */
@VeridgerKind("INT")
@FullAdminTest
@RequiredArgsConstructor
// alone: every test stores the settings of the server again, and some revoke every connection
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
class OAuthApiTest {

    private static final YamlCeiling CEILING = new YamlCeiling(true, true, 100, OAuthSettingService.DEFAULT_PRUNE_RETENTION);

    private final MockMvc mvc;
    private final TestSql jdbc;
    private final Clock clock;
    private final OAuthAdminService oauth;
    private final OAuthSettingService settings;

    private Browser owner;
    private String csrf;

    @BeforeEach
    void signIn() throws Exception {
        owner = Browser.signedIn(mvc);
        csrf = owner.csrfOf("/oauth");
    }

    @AfterEach
    void restoreTheSettingsOfTheServer() {
        store(null);
    }

    /** Stores the settings as another owner does on the console. */
    private void store(@Nullable Integer dcrMaxClients) {
        settings.update(new UpdateSettingCommand(OAuthOperationalState.ON, null, dcrMaxClients, null, List.of()),
                OAuthSettingService.shown(settings.readStored()), CEILING, TestOwners.OWNER, () -> { });
    }

    private ResultActions read(String uri, Object... variables) throws Exception {
        return owner.perform(owner.get(uri, variables).accept(MediaType.APPLICATION_JSON));
    }

    private ResultActions post(String uri, String body) throws Exception {
        return owner.perform(owner.json(uri, csrf, body));
    }

    private ResultActions patchSettings(String body) throws Exception {
        return owner.perform(owner.json("/api/oauth-settings", csrf, body).with(request -> {
            request.setMethod(HttpMethod.PATCH.name());
            return request;
        }));
    }

    private static String body(ResultActions answer) throws Exception {
        return answer.andReturn().getResponse().getContentAsString();
    }

    private String client(String name) {
        return oauth.registerManualClient(new ManualClientCommand(name, List.of("https://client.example.test/cb"),
                OAuthClientAuthMethod.NONE), TestOwners.OWNER).client().clientId();
    }

    private String connection(String clientId) {
        String familyId = UUID.randomUUID().toString();
        jdbc.sql("""
                INSERT INTO oauth_token_family (
                    family_id, client_id, author_id, resource_uri, granted_scopes, approved_by,
                    created_at, refreshed_at, expires_at
                ) VALUES (
                    :family, :client, 'oauth:api', 'http://127.0.0.1:8765/mcp', 'mcp:tools', 'token:owner',
                    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '7' DAY
                )
                """).param("family", familyId).param("client", clientId).update();
        return familyId;
    }

    private boolean ended(String familyId) {
        return jdbc.sql("SELECT COUNT(*) FROM oauth_token_family WHERE family_id = :id AND revoked_at IS NOT NULL")
                .param("id", familyId).query(Integer.class).single() == 1;
    }

    private List<@Nullable String> audits(String operation, String text) {
        return jdbc.sql("SELECT actor || ' ' || subject || ' ' || COALESCE(detail, '') FROM owner_audit "
                        + "WHERE operation = :operation").param("operation", operation).query(String.class).list().stream()
                .filter(row -> row != null && row.contains(text)).toList();
    }

    /** Every page of the list of clients: the other tests leave their clients in the shared database. */
    private String listedClients() throws Exception {
        String page = body(read("/api/oauth-clients?limit=100").andExpect(status().isOk()));
        StringBuilder pages = new StringBuilder(page);
        String next = JsonPath.read(page, "$.nextCursor");
        while (next != null) {
            page = body(read("/api/oauth-clients?limit=100&cursor={cursor}", next).andExpect(status().isOk()));
            pages.append(page);
            next = JsonPath.read(page, "$.nextCursor");
        }
        return pages.toString();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10204")
    @Test
    @DisplayName("a client with a secret is registered with 201; only that answer has the secret: the list has neither the secret nor its hash, and the audit row of the owner does not have it")
    void aClientSecretIsAnsweredOnce() throws Exception {
        String name = "Api " + UUID.randomUUID();

        String created = body(post("/api/oauth-clients", """
                {"clientName": "%s", "redirectUris": ["https://client.example.test/cb"], "authMethod": "client_secret_basic"}
                """.formatted(name)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.client.clientName").value(name))
                .andExpect(jsonPath("$.client.authMethod").value("client_secret_basic")));

        String clientId = JsonPath.read(created, "$.client.clientId");
        String secret = JsonPath.read(created, "$.clientSecret");
        String hash = jdbc.sql("SELECT secret_hash FROM oauth_client WHERE client_id = :id").param("id", clientId)
                .query(String.class).single();
        assertThat(Sha256.ofText(secret).hex()).as("the secret that was answered is the one the client signs in with")
                .isEqualTo(hash);
        assertThat(listedClients()).contains(clientId).doesNotContain(secret, hash);
        assertThat(audits("OAUTH_CLIENT_ADDED", clientId)).singleElement().asString().startsWith("token:owner ")
                .doesNotContain(secret, hash);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10205")
    @Test
    @DisplayName("a client without an authentication method is public and has no secret; an unknown method is 400 on auth_method with the methods there are, and registers nothing")
    void theAuthenticationMethodIsOptionalAndChecked() throws Exception {
        String name = "Api " + UUID.randomUUID();

        post("/api/oauth-clients", """
                {"clientName": "%s", "redirectUris": ["http://127.0.0.1:41000/cb"]}
                """.formatted(name)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.client.authMethod").value("none"))
                .andExpect(jsonPath("$.clientSecret").value((Object) null));
        post("/api/oauth-clients", """
                {"clientName": "Refused %s", "redirectUris": ["http://127.0.0.1:41000/cb"], "authMethod": "password"}
                """.formatted(name)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].path").value("authMethod"))
                .andExpect(jsonPath("$.errors[0].allowed.length()").value(3));

        assertThat(jdbc.sql("SELECT client_name FROM oauth_client WHERE client_name LIKE :name").param("name", "%" + name)
                .query(String.class).list()).containsExactly(name);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10206")
    @Test
    @DisplayName("the revocation of a client ends its connections and says how many; the client leaves the list, and the same revocation again is 404")
    void aClientIsRevokedWithItsConnections() throws Exception {
        String clientId = client("Api " + UUID.randomUUID());
        String family = connection(clientId);

        owner.perform(owner.json("/api/oauth-clients/" + clientId + "/revoke", csrf, null)).andExpect(status().isOk())
                .andExpect(jsonPath("$.clientId").value(clientId)).andExpect(jsonPath("$.revokedGrants").value(1));

        assertThat(ended(family)).isTrue();
        assertThat(listedClients()).doesNotContain(clientId);
        owner.perform(owner.json("/api/oauth-clients/" + clientId + "/revoke", csrf, null))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10207")
    @Test
    @DisplayName("the connections of one client are read page by page with the cursor of each answer, each once and no other client's; a connection that is revoked leaves the list, and a cursor that no answer gave is 400")
    void connectionsAreListedAndRevoked() throws Exception {
        String clientId = client("Api " + UUID.randomUUID());
        List<String> own = List.of(connection(clientId), connection(clientId), connection(clientId));
        connection(client("Other " + UUID.randomUUID()));

        assertThat(connectionsOf(clientId)).containsExactlyInAnyOrderElementsOf(own);

        owner.perform(owner.json("/api/oauth-grants/" + own.getFirst() + "/revoke", csrf, null)).andExpect(status().isOk())
                .andExpect(jsonPath("$.familyId").value(own.getFirst()));
        assertThat(ended(own.getFirst())).isTrue();
        assertThat(connectionsOf(clientId)).containsExactlyInAnyOrderElementsOf(own.subList(1, 3));
        read("/api/oauth-grants?cursor=nowhere").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].path").value("cursor"));
    }

    /** The connections that the pages of two give, following the cursors to the end. */
    private List<String> connectionsOf(String clientId) throws Exception {
        String page = body(read("/api/oauth-grants?limit=2&clientId={client}", clientId).andExpect(status().isOk()));
        List<String> found = new ArrayList<>(JsonPath.<List<String>>read(page, "$.grants[*].familyId"));
        String next = JsonPath.read(page, "$.nextCursor");
        while (next != null) {
            page = body(read("/api/oauth-grants?limit=2&clientId={client}&cursor={cursor}", clientId, next)
                    .andExpect(status().isOk()));
            found.addAll(JsonPath.<List<String>>read(page, "$.grants[*].familyId"));
            next = JsonPath.read(page, "$.nextCursor");
        }
        return found;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10208")
    @Test
    @DisplayName("the revocation of every connection is 403 REAUTH_REQUIRED and ends none until the owner has authenticated again; then it ends them all, and the reason is in the audit trail; a request without a reason is 400 and keeps the re-authentication")
    void everyConnectionIsRevokedAfterAReauthentication() throws Exception {
        String family = connection(client("Api " + UUID.randomUUID()));
        String reason = "Incident " + UUID.randomUUID();
        String request = "{\"reason\": \"" + reason + "\"}";

        post("/api/oauth-grants/revoke-all", request).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("REAUTH_REQUIRED"));
        assertThat(ended(family)).isFalse();

        owner.perform(owner.form("/reauth/token", Form.of("token", AdminTestSettings.TOKEN, "returnTo", "/oauth"), csrf))
                .andExpect(redirectedUrl("/oauth"));
        post("/api/oauth-grants/revoke-all", "{\"reason\": \" \"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].path").value("reason"));
        int revoked = JsonPath.read(body(post("/api/oauth-grants/revoke-all", request).andExpect(status().isOk())),
                "$.revokedGrants");
        assertThat(revoked).isPositive();
        assertThat(ended(family)).isTrue();
        assertThat(audits("OAUTH_GRANT_REV_ALL", reason)).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10209")
    @Test
    @DisplayName("a signing key that only verifies is retired; the same request again says that it was retired already, with the same time; the answers hold the id, the outcome and the time, nothing of the key")
    void aSigningKeyIsRetired() throws Exception {
        String keyId = "ok_api_" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("INSERT INTO oauth_signing_key (key_id, public_key, key_state, created_at) "
                        + "VALUES (:id, :key, 'VERIFY_ONLY', :createdAt)").param("id", keyId).param("key", publicKey())
                .param("createdAt", Timestamp.from(clock.instant().minusSeconds(60))).update();

        Map<String, Object> retired = JsonPath.read(body(owner.perform(
                owner.json("/api/oauth-keys/" + keyId + "/retire", csrf, null)).andExpect(status().isOk())), "$");
        Map<String, Object> again = JsonPath.read(body(owner.perform(
                owner.json("/api/oauth-keys/" + keyId + "/retire", csrf, null)).andExpect(status().isOk())), "$");

        assertThat(retired).containsOnlyKeys("keyId", "outcome", "retiredAt").containsEntry("keyId", keyId)
                .containsEntry("outcome", "RETIRED");
        assertThat(again).containsEntry("outcome", "ALREADY_RETIRED").containsEntry("retiredAt", retired.get("retiredAt"));
        assertThat(jdbc.sql("SELECT key_state FROM oauth_signing_key WHERE key_id = :id").param("id", keyId)
                .query(String.class).single()).isEqualTo("RETIRED");
    }

    private static String publicKey() throws NoSuchAlgorithmException {
        return Base64.getEncoder().encodeToString(KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic()
                .getEncoded());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10210")
    @Test
    @DisplayName("a rotation of the signing key is recorded with 201 and its note; while it waits, the rotation that a second owner asks for is 409 OAUTH_KEY_ROTATE_LIMIT and is not recorded")
    void oneRotationWaitsAtATime() throws Exception {
        try (SetAsideKeyRequests _ = SetAsideKeyRequests.of(jdbc, clock)) {
            String id = JsonPath.read(body(post("/api/oauth-key-rotations", "{\"note\": \"Yearly\"}")
                    .andExpect(status().isCreated()).andExpect(jsonPath("$.requestedBy").value("token:owner"))
                    .andExpect(jsonPath("$.note").value("Yearly"))), "$.id");
            post("/api/oauth-key-rotations", "{}").andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("OAUTH_KEY_ROTATE_LIMIT"));

            assertThat(jdbc.sql("SELECT id FROM oauth_key_request WHERE fulfilled_at IS NULL").query(String.class).list())
                    .containsExactly(id);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10211")
    @Test
    @DisplayName("the settings are read with their fingerprint; the state is set with it and the other values stay; the answer has the fingerprint of the next change")
    void theStateIsSetOnWhatWasRead() throws Exception {
        store(33);
        String read = body(read("/api/oauth-settings").andExpect(status().isOk())
                .andExpect(jsonPath("$.opState").value("ON")).andExpect(jsonPath("$.dcrMaxClients").value(33))
                .andExpect(jsonPath("$.dcrEnabled").value((Object) null)));

        String paused = body(patchSettings(change("PAUSED", JsonPath.read(read, "$.shown"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.opState").value("PAUSED")).andExpect(jsonPath("$.dcrMaxClients").value(33))
                .andExpect(jsonPath("$.updatedBy").value("token:owner")));
        patchSettings(change("OFF", JsonPath.read(paused, "$.shown"))).andExpect(status().isOk());

        assertThat(settings.readStored().opState()).isEqualTo(OAuthOperationalState.OFF);
        assertThat(settings.readStored().dcrMaxClients()).isEqualTo(33);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10212")
    @Test
    @DisplayName("a state decided on settings that somebody else changed since is 409 CHANGED_SINCE_READ, one without a fingerprint is 400 on shown, and ON is 400 on op_state: the stored settings stay as they are")
    void aChangeOfSomebodyElseIsNotOverwritten() throws Exception {
        String read = JsonPath.read(body(read("/api/oauth-settings")), "$.shown");
        store(44);

        patchSettings(change("OFF", read)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CHANGED_SINCE_READ"));
        patchSettings("{\"opState\": \"OFF\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].path").value("shown"));
        patchSettings(change("ON", OAuthSettingService.shown(settings.readStored()))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].path").value("opState"));

        assertThat(settings.readStored().opState()).isEqualTo(OAuthOperationalState.ON);
        assertThat(settings.readStored().dcrMaxClients()).isEqualTo(44);
    }

    private static String change(String state, String shown) {
        return "{\"opState\": \"" + state + "\", \"shown\": \"" + shown + "\"}";
    }

    /**
     * The rotation requests of the shared database that would refuse a new one, set aside while a test asks for a rotation of
     * its own: only one request may wait, and the cooldown runs on a clock that stands still. {@link #close} removes the
     * requests that were made meanwhile and puts the others back as they were. It is here, in a class that holds the stored
     * OAuth rows alone; a test of another class that uses it holds them alone too.
     */
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    static final class SetAsideKeyRequests implements AutoCloseable {

        private record Row(String id, String requestedBy, Timestamp requestedAt, @Nullable Timestamp fulfilledAt,
                @Nullable String newKeyId, @Nullable String note) {
        }

        private final TestSql jdbc;
        private final List<String> stored;
        private final List<Row> aside;

        static SetAsideKeyRequests of(TestSql jdbc, Clock clock) {
            List<String> stored = ids(jdbc);
            List<Row> aside = jdbc.sql("SELECT id, requested_by, requested_at, fulfilled_at, new_key_id, note "
                            + "FROM oauth_key_request WHERE fulfilled_at IS NULL OR requested_at > :cooldownStart")
                    .param("cooldownStart", Timestamp.from(clock.instant().minus(OAuthKeyAdminService.ROTATION_COOLDOWN)))
                    .query((row, _) -> new Row(row.getString("id"), row.getString("requested_by"),
                            row.getTimestamp("requested_at"), row.getTimestamp("fulfilled_at"), row.getString("new_key_id"),
                            row.getString("note")))
                    .list();
            aside.forEach(row -> delete(jdbc, row.id()));
            return new SetAsideKeyRequests(jdbc, stored, aside);
        }

        @Override
        public void close() {
            ids(jdbc).stream().filter(id -> !stored.contains(id)).forEach(id -> delete(jdbc, id));
            aside.forEach(row -> jdbc.sql("INSERT INTO oauth_key_request "
                            + "(id, requested_by, requested_at, fulfilled_at, new_key_id, note) "
                            + "VALUES (:id, :by, :at, :fulfilledAt, :newKey, :note)")
                    .param("id", row.id()).param("by", row.requestedBy()).param("at", row.requestedAt())
                    .param("fulfilledAt", row.fulfilledAt()).param("newKey", row.newKeyId()).param("note", row.note())
                    .update());
        }

        private static List<String> ids(TestSql jdbc) {
            return jdbc.sql("SELECT id FROM oauth_key_request").query(String.class).list().stream()
                    .<String>map(Objects::requireNonNull).toList();
        }

        private static void delete(TestSql jdbc, String id) {
            jdbc.sql("DELETE FROM oauth_key_request WHERE id = :id").param("id", id).update();
        }
    }
}
