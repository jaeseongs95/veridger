// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

/**
 * Asks a reviewer to let one case of the plan of a milestone pass without a met result ({@code action} {@code request}: the
 * case by {@code caseId} or {@code key}, what it lets pass, {@code kind}), or takes a request back ({@code withdraw}: the
 * waiver by {@code waiverId} and the version read). Only inside {@code ledger_batch}; a reviewer decides with
 * {@code ledger_review}.
 */
public record TestWaiverCommand(String operationKey, String projectId, String action, String milestoneId, String milestone,
        String caseId, String key, String kind, String waiverId, Long expectedVersion, String reason)
        implements WriteCommand {
}
