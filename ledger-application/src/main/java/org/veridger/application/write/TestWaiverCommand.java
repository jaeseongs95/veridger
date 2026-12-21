// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;

/**
 * Asks a reviewer to let one active case linked to a milestone count as waived without a met result ({@code action}
 * {@code request}: the case by {@code caseId} or automated {@code testRef}, and waiver {@code kind}), or takes a
 * request back ({@code withdraw}: {@code waiverId} and {@code expectedVersion}). Only inside {@code ledger_batch}; a
 * reviewer decides with {@code ledger_review}.
 */
public record TestWaiverCommand(String operationKey, String projectId, @Nullable String action,
        @Nullable String milestoneId, @Nullable String milestone, @Nullable String caseId, @Nullable String testRef,
        @Nullable String kind, @Nullable String waiverId, @Nullable Long expectedVersion, @Nullable String reason)
        implements WriteCommand {
}
