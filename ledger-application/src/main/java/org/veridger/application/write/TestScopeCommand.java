// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

/**
 * Adds a selector to the test scope of an issue or a task, or takes one away ({@code action} {@code add} or {@code remove}).
 * An added selector picks cases of the plan of a milestone of its owner ({@code milestoneId} or {@code milestone}; the only
 * milestone of the owner when neither is given) by {@code kind} and {@code pattern}, to include or exclude them ({@code mode});
 * a removal names the selector by its number. Only inside {@code ledger_batch}.
 */
public record TestScopeCommand(String operationKey, String projectId, String entity, String id, String action,
        String milestoneId, String milestone, String mode, String kind, String pattern, Integer selectorNo, String reason)
        implements WriteCommand {
}
