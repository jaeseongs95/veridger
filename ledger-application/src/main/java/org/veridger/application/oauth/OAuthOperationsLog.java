// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.rule.OAuthRevocationReason;

/**
 * The operational log of the OAuth paths: registrations, token issues and refreshes, revocations and the detection of a
 * replayed authorization code or a reused refresh token. A line names a client by its client ID, a grant by its token family
 * ID (the ID {@code oauth-grant-revoke} takes), a session by its author ID and an actor by its identity. It never carries a
 * token, an authorization code, a handoff, a client secret or a value a client chose freely (such as its name), so the log
 * can neither replay a grant nor be forged line by line by a client.
 */
final class OAuthOperationsLog {

    private static final Logger LOG = LoggerFactory.getLogger(OAuthOperationsLog.class);

    private OAuthOperationsLog() {
    }

    static void clientRegistered(String clientId, OAuthRegistrationKind kind, OAuthClientAuthMethod method, String by) {
        LOG.info("oauth client {} registered ({}, auth method {}) by {}", clientId, kind, method.wireValue(), by);
    }

    static void clientUpdated(String clientId, int redirectUriCount, String by) {
        LOG.info("oauth client {} updated (redirects {}) by {}", clientId, redirectUriCount, by);
    }

    static void clientRevoked(String clientId, int cascadedFamilies, String by) {
        LOG.info("oauth client {} revoked by {}; token families revoked with it: {}", clientId, by, cascadedFamilies);
    }

    static void familyIssued(String familyId, String clientId, String author, String scopes) {
        LOG.info("oauth token family {} issued to client {} for {} (scopes {})", familyId, clientId, author, scopes);
    }

    static void familyRefreshed(String familyId, String clientId) {
        LOG.debug("oauth token family {} refreshed by client {}", familyId, clientId);
    }

    static void familyRevoked(String familyId, String clientId, OAuthRevocationReason reason, String by) {
        LOG.info("oauth token family {} of client {} revoked ({}) by {}", familyId, clientId, reason, by);
    }

    static void codeReplayed(String clientId, String familyId) {
        LOG.warn("oauth authorization code used again by client {}: token family {} is revoked", clientId, familyId);
    }

    static void refreshTokenReused(String clientId, String familyId) {
        LOG.warn("oauth refresh token used again by client {}: token family {} is revoked", clientId, familyId);
    }

    static void dcrCapacityReached(int limit) {
        LOG.warn("oauth dynamic registration refused: live dynamic client limit {} reached", limit);
    }

    static void pendingConsentCapacityReached(String clientId) {
        LOG.warn("oauth pending consent refused for client {}: capacity limit reached (global={} per_client={})",
                clientId, OAuthConsentService.MAX_PENDING_CONSENTS_GLOBAL,
                OAuthConsentService.MAX_PENDING_CONSENTS_PER_CLIENT);
    }

    static void allFamiliesRevoked(int count, String by) {
        LOG.info("oauth all live token families revoked (count={}) by {}", count, by);
    }

    static void dcrPruned(int count, String by) {
        LOG.info("oauth unused dynamic clients pruned immediately (count={}) by {}", count, by);
    }

    static void pendingConsentsCleared(int count, String by) {
        LOG.info("oauth pending consents cleared (count={}) by {}", count, by);
    }

    static void settingUpdated(String opState, String by) {
        LOG.info("oauth runtime setting updated (op_state={}) by {}", opState, by);
    }

    static void keyRotationRequested(String rotationId, String by) {
        LOG.info("oauth signing key rotation requested ({}) by {}", rotationId, by);
    }
}
