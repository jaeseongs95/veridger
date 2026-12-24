// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.rule.OAuthKeyState;

/** Plain ANSI SQL persistence for {@code oauth_signing_key} public key metadata. */
@Repository
@Validated
@RequiredArgsConstructor
public class OAuthSigningKeyRepository {

    private static final String COLUMNS = "key_id, public_key, key_state, created_at, retired_at";

    private final JdbcClient jdbc;

    public void insert(@Valid OAuthSigningKey key) {
        jdbc.sql("INSERT INTO oauth_signing_key (" + COLUMNS + ") VALUES (:keyId, :publicKey, :state, :createdAt, :retiredAt)")
                .param("keyId", key.keyId())
                .param("publicKey", key.publicKey())
                .param("state", key.state().name())
                .param("createdAt", UtcTime.toDb(key.createdAt()))
                .param("retiredAt", UtcTime.toDb(key.retiredAt()))
                .update();
    }

    public Optional<OAuthSigningKey> findByKeyId(String keyId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM oauth_signing_key WHERE key_id = :keyId")
                .param("keyId", keyId)
                .query((rs, _) -> readRow(rs))
                .optional();
    }

    public List<OAuthSigningKey> findAllOrdered() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM oauth_signing_key ORDER BY created_at DESC, key_id")
                .query((rs, _) -> readRow(rs))
                .list();
    }

    public List<OAuthSigningKey> findVerifyingOrdered() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM oauth_signing_key "
                + "WHERE key_state IN (:active, :verifyOnly) ORDER BY created_at DESC, key_id")
                .param("active", OAuthKeyState.ACTIVE.name())
                .param("verifyOnly", OAuthKeyState.VERIFY_ONLY.name())
                .query((rs, _) -> readRow(rs))
                .list();
    }

    /**
     * The keys that the JWKS publishes at a moment: {@code ACTIVE} and {@code VERIFY_ONLY} keys, and the
     * {@code RETIRED} keys retired after {@code retiredAfter}.
     */
    public List<OAuthSigningKey> findPublishedOrdered(Instant retiredAfter) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM oauth_signing_key WHERE key_state IN (:active, :verifyOnly) "
                + "OR (key_state = :retired AND retired_at > :after) ORDER BY created_at DESC, key_id")
                .param("active", OAuthKeyState.ACTIVE.name())
                .param("verifyOnly", OAuthKeyState.VERIFY_ONLY.name())
                .param("retired", OAuthKeyState.RETIRED.name())
                .param("after", UtcTime.toDb(retiredAfter))
                .query((rs, _) -> readRow(rs))
                .list();
    }

    /** The ids of the {@code VERIFY_ONLY} and {@code RETIRED} keys, which never sign again. */
    public List<String> findKeyIdsThatStoppedSigning() {
        return jdbc.sql("SELECT key_id FROM oauth_signing_key WHERE key_state IN (:verifyOnly, :retired)")
                .param("verifyOnly", OAuthKeyState.VERIFY_ONLY.name())
                .param("retired", OAuthKeyState.RETIRED.name())
                .query((rs, _) -> rs.getString(1))
                .list();
    }

    public boolean transitionState(String keyId, OAuthKeyState fromState, OAuthKeyState toState,
            @Nullable Instant retiredAt) {
        // the end is never before the beginning: the clock may have been set back in between
        return jdbc.sql("UPDATE oauth_signing_key SET key_state = :toState, "
                + "retired_at = CASE WHEN created_at > :retiredAt THEN created_at ELSE :retiredAt END "
                + "WHERE key_id = :keyId AND key_state = :fromState")
                .param("toState", toState.name())
                .param("retiredAt", UtcTime.toDb(retiredAt))
                .param("keyId", keyId)
                .param("fromState", fromState.name())
                .update() == 1;
    }

    private static OAuthSigningKey readRow(ResultSet rs) throws SQLException {
        return new OAuthSigningKey(
                rs.getString("key_id"),
                rs.getString("public_key"),
                OAuthKeyState.valueOf(rs.getString("key_state")),
                Objects.requireNonNull(UtcTime.read(rs, "created_at")),
                UtcTime.read(rs, "retired_at"));
    }
}
