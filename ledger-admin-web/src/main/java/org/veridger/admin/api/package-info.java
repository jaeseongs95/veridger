// SPDX-License-Identifier: AGPL-3.0-or-later

/**
 * The administration API: what the owner does on the pages of the console and with the owner commands of {@code ledger-server-tool}, as
 * JSON below {@code /api}. A controller has a request and an answer of its own form and calls the application service that the
 * command calls. Who may read and write is decided by the security chain for every path below {@code /api}, and an unknown field
 * of a request is refused for every controller of this package ({@link org.veridger.admin.api.ApiRequestBodies}).
 *
 * <p>A value is never null unless its type says {@code @Nullable}.
 */
@NullMarked
package org.veridger.admin.api;

import org.jspecify.annotations.NullMarked;
