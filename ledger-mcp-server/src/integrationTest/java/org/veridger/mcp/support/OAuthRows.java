// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.veridger.testplatform.database.TestSql;

/**
 * The clients and authorization codes that an OAuth test starts from, written into the tables as the owner's console
 * and consent screen leave them, and what the tests read back.
 */
public final class OAuthRows {

    public static final String REDIRECT = "http://127.0.0.1:51301/oauth/callback";
    public static final String RESOURCE = "http://127.0.0.1:8765/mcp";
    public static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk-contract";
    public static final String SECRET = "ocs_contract-test-secret-of-a-confidential-client";
    public static final String FULL_SCOPE = "mcp:tools offline_access";

    /** Ids far above the ones the counter of the server gives out. */
    private static final AtomicLong CODE_ID = new AtomicLong(1_000_000);

    private final TestSql jdbc;
    private final Clock clock;

    public OAuthRows(TestSql jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public static String sha256Hex(String text) {
        return HexFormat.of().formatHex(sha256(text));
    }

    /** A new client with the authentication method as the table names it, and {@link #SECRET} unless it is public. */
    public String client(String authMethod) {
        String clientId = "oc_contract-" + UUID.randomUUID();
        jdbc.sql("INSERT INTO oauth_client (client_id, secret_hash, client_name, redirect_uris_json, reg_kind, "
                + "auth_method, created_at, created_by) VALUES (:id, :hash, 'Contract', :uris, 'MANUAL', :method, "
                + ":now, 'passkey:owner')")
                .param("id", clientId)
                .param("hash", "NONE".equals(authMethod) ? null : sha256Hex(SECRET))
                .param("uris", "[\"" + REDIRECT + "\"]")
                .param("method", authMethod)
                .param("now", at(clock.instant()))
                .update();
        return clientId;
    }

    /** An authorization code of the client for {@link #FULL_SCOPE}, not used, that ends {@code seconds} from now. */
    public String code(String clientId, long seconds) {
        String code = "code-" + UUID.randomUUID();
        Instant now = clock.instant();
        jdbc.sql("INSERT INTO oauth_auth_code (id, handoff_hash, code_hash, client_id, author_id, owner_identity, "
                + "redirect_uri, code_challenge, resource_uri, granted_scopes, issued_at, handoff_expires_at, "
                + "handed_off_at, expires_at) VALUES (:id, :handoff, :code, :client, 'oauth:contract', "
                + "'passkey:owner', :redirect, :challenge, :resource, :scopes, :now, :expires, :now, :expires)")
                .param("id", CODE_ID.incrementAndGet())
                .param("handoff", sha256Hex("handoff-" + code))
                .param("code", sha256Hex(code))
                .param("client", clientId)
                .param("redirect", REDIRECT)
                .param("challenge", Base64.getUrlEncoder().withoutPadding().encodeToString(sha256(VERIFIER)))
                .param("resource", RESOURCE)
                .param("scopes", FULL_SCOPE)
                .param("now", at(now))
                .param("expires", at(now.plusSeconds(seconds)))
                .update();
        return code;
    }

    public String code(String clientId) {
        return code(clientId, 120);
    }

    /** Whether the code has been exchanged. */
    public boolean used(String code) {
        return jdbc.sql("SELECT COUNT(*) FROM oauth_auth_code WHERE code_hash = :hash AND consumed_at IS NOT NULL")
                .param("hash", sha256Hex(code)).query(Long.class).single() == 1;
    }

    /** Removes the client with its codes, connections and tokens, whoever registered it. */
    public static void forget(TestSql jdbc, String clientId) {
        for (String delete : List.of("DELETE FROM oauth_auth_code WHERE client_id = :client",
                "DELETE FROM oauth_refresh_token WHERE family_id IN "
                        + "(SELECT family_id FROM oauth_token_family WHERE client_id = :client)",
                "DELETE FROM oauth_token_family WHERE client_id = :client",
                "DELETE FROM oauth_client WHERE client_id = :client")) {
            jdbc.sql(delete).param("client", clientId).update();
        }
    }

    public long families(String clientId) {
        return jdbc.sql("SELECT COUNT(*) FROM oauth_token_family WHERE client_id = :client")
                .param("client", clientId).query(Long.class).single();
    }

    /** Why each family of the client was revoked, {@code LIVE} for one that was not. */
    public String familyState(String clientId) {
        return jdbc.sql("SELECT COALESCE(revocation_reason, 'LIVE') FROM oauth_token_family "
                + "WHERE client_id = :client ORDER BY 1")
                .param("client", clientId).query(String.class).list().stream()
                .reduce((a, b) -> a + "," + b).orElse("");
    }

    public @Nullable String secretHash(String clientId) {
        return jdbc.sql("SELECT secret_hash FROM oauth_client WHERE client_id = :client")
                .param("client", clientId).query(String.class).list().getFirst();
    }

    private static LocalDateTime at(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
