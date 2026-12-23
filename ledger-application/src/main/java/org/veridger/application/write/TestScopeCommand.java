// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;

/**
 * Adds a selector to the test scope of an issue or a task, or takes one away ({@code action} {@code add} or {@code remove}).
 * An added selector picks cases linked to a milestone of its owner ({@code milestoneId} or {@code milestone}; the only
 * milestone of the owner when neither is given) by {@code kind} and {@code pattern}, to include or exclude them ({@code mode}):
 * one case by its number ({@code CASE}), or the cases of a tag ({@code TAG}) or of a kind of case ({@code KIND});
 * a removal names the selector by its number. Only inside {@code ledger_batch}.
 */
public record TestScopeCommand(String operationKey, String projectId, String entity, String id, @Nullable String action,
        @Nullable String milestoneId, @Nullable String milestone, @Nullable String mode, @Nullable String kind,
        @Nullable String pattern, @Nullable Integer selectorNo, @Nullable String reason)
        implements WriteCommand {
}
