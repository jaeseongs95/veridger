// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

/**
 * The rows of {@code id_counter}: the surrogate keys that need a sequence of numbers (no IDENTITY, no sequence).
 *
 * <p>The row of a counter is locked by the UPDATE that takes a number and stays locked until the transaction ends, so the order in
 * which one transaction takes numbers is a lock order. Numbers are taken after the project, entity and grant rows of the use case
 * (the order of {@code LockOrder}), and every use case that takes more than one number takes them in this one order:
 * {@code DELIVERABLE}, {@code ISSUE_CASE}, {@code HISTORY} (the writes and the batch), and {@code SESSION_GRANT},
 * {@code SESSION_KEY}, {@code SESSION_TOKEN}, {@code HOST_KEY}, {@code OAUTH_SIGNING_KEY}, {@code OAUTH_AUTH_CODE},
 * {@code OWNER_AUDIT} (the owner's operations; OAuth consent takes {@code SESSION_GRANT} and {@code OAUTH_AUTH_CODE}, then writes
 * its audit row, and only then locks the live client row it writes its code for). The audit row of the owner is always the
 * last number of its transaction.
 *
 * <p>The exceptions are the owner's operations on the passkeys ({@code PasskeyService}), on the admin sessions
 * ({@code AdminSessionService}), and standalone OAuth client/family administration ({@code OAuthAdminService}): they take no other
 * number, so the audit row that they take first is also the last one, and it is the lock that serializes them, before the passkey,
 * policy, client, and family rows they change. The revocations of an admin session family that the server makes itself lock the row of
 * {@code OWNER_AUDIT} first as well: they take its number before the family row, and leave it unused when another path revoked
 * the family at that moment.
 */
public enum Counter {
    HISTORY,
    DELIVERABLE,
    ISSUE_CASE,
    SESSION_GRANT,
    SESSION_KEY,
    SESSION_TOKEN,
    HOST_KEY,
    OAUTH_SIGNING_KEY,
    OAUTH_AUTH_CODE,
    OWNER_AUDIT
}
