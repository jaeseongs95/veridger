// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;

/**
 * Adds a link of a record to the test cases that check it, takes one away, or carries one to another item ({@code action}
 * {@code add}, {@code remove} or {@code carry}). The record is an issue, a task, a specification, an observed case of an issue, a
 * decision record or a work rule ({@code entity}, {@code id}). An added link names one case by its number ({@code kind}
 * {@code CASE}); on an issue or a task it may also pick the cases of a tag ({@code TAG}) or of a kind of case ({@code KIND}), to
 * include or exclude them ({@code mode}), among the cases linked to the milestone that judges the work ({@code milestoneId} or
 * {@code milestone}; the only milestone of the record when neither is given). On a specification or a task a link may name the item
 * that the case checks by its number ({@code item}). A removal and a carry name the link by its number ({@code linkNo}); a carry
 * names the item it checks from now on. Only inside {@code ledger_batch}.
 */
public record TestLinkCommand(@Nullable String operationKey, String projectId, String entity, String id,
        @Nullable String action,
        @Nullable String milestoneId, @Nullable String milestone, @Nullable String mode, @Nullable String kind,
        @Nullable String pattern, @Nullable Integer item, @Nullable Integer linkNo, @Nullable String reason)
        implements WriteCommand {
}
