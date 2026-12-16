// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

/**
 * Asks a reviewer to let one active case linked to a milestone count as waived without a met result ({@code action}
 * {@code request}: the case by {@code caseId} or automated {@code testRef}, and waiver {@code kind}), or takes a
 * request back ({@code withdraw}: {@code waiverId} and {@code expectedVersion}). Only inside {@code ledger_batch}; a
 * reviewer decides with {@code ledger_review}.
 */
public record TestWaiverCommand(String operationKey, String projectId, String action, String milestoneId,
        String milestone, String caseId, String testRef, String kind, String waiverId, Long expectedVersion,
        String reason) implements WriteCommand {
}
