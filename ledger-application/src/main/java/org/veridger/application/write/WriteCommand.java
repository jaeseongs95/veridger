// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;

/** What every write request carries: the operation key (the idempotency key, required) and the reason. */
public sealed interface WriteCommand
        permits SaveCommand, TransitionCommand, RecordDeliverableCommand, RecordCaseCommand, LinkCommand, CorrectCommand,
        AdrSaveCommand, RecordVerificationCommand, TestCaseSaveCommand, TestSyncCommand, TestResultsCommand,
        TestLinkCommand, TestTagCommand, PurposeCommand, RuleProposeCommand, RulesAckCommand,
        RuleDecideCommand, RulesPublishCommand {

    /** The idempotency key as text; the server never makes one up, so an absent or empty key is refused (VALIDATION_FAILED, path {@code operationKey}). */
    @Nullable String operationKey();

    @Nullable String reason();
}
