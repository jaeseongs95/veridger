// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;

/**
 * The place a keyset page of rows listed newest first starts after: the creation time and the id of the last row of the page
 * before (rows created at the same time are in the order of their ids).
 */
public record CreatedKey(Instant createdAt, String id) {
}
