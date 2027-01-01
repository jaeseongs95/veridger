// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;

/**
 * Makes a tag of the test cases of a project, renames it, retires it or brings it back ({@code action} {@code create},
 * {@code rename}, {@code retire} or {@code restore}). The code names the tag and never changes. Only inside {@code ledger_batch}.
 */
public record TestTagCommand(@Nullable String operationKey, @Nullable String projectId, @Nullable String action,
        @Nullable String code,
        @Nullable String name, @Nullable Long expectedVersion, @Nullable String reason) implements WriteCommand {
}
