// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

/**
 * The rows of {@code id_counter}: the surrogate keys that need a sequence of numbers (no IDENTITY, no sequence).
 *
 * <p>The row of a counter is locked by the UPDATE that takes a number and stays locked until the transaction ends, so the order in
 * which one transaction takes numbers is a lock order. Numbers are taken after the project, entity and grant rows of the use case
 * (the order of {@code LockOrder}), and every use case that takes more than one number takes them in this one order:
 * {@code DELIVERABLE}, {@code ISSUE_CASE}, {@code HISTORY} (the writes and the batch), and {@code SESSION_GRANT},
 * {@code SESSION_KEY}, {@code SESSION_TOKEN}, {@code HOST_KEY}, {@code OWNER_AUDIT} (the owner's operations; the registration of a
 * host key takes its key number, then writes its audit row). The audit row of the owner is always the last number of its transaction.
 *
 * <p>The exceptions are the owner's operations on the passkeys ({@code PasskeyService}) and on the admin sessions
 * ({@code AdminSessionService}): they take no other number, so their audit row, taken first, is also their last, and it is the
 * lock that serializes them, before the passkey, policy and session family rows they change.
 */
public enum Counter {
    HISTORY, DELIVERABLE, ISSUE_CASE, SESSION_GRANT, SESSION_KEY, SESSION_TOKEN, HOST_KEY, OWNER_AUDIT
}
