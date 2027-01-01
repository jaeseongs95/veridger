// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;

/**
 * Proposes a purpose of a project, a new text for a confirmed one ({@code action} {@code propose} with {@code id}) or its
 * retirement ({@code propose_retire}); the owner confirms, refuses or retires one ({@code confirm}, {@code refuse},
 * {@code retire}) at the admin console. Agents write it only inside {@code ledger_batch}.
 */
public record PurposeCommand(@Nullable String operationKey, @Nullable String projectId, @Nullable String action,
        @Nullable String id,
        @Nullable String text, @Nullable Long expectedVersion, @Nullable String reason) implements WriteCommand {
}
