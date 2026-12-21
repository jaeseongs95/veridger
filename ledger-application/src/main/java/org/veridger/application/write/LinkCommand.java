// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;

/** Links (or unlinks) two entities; the kind is issue_task, issue_spec, spec_task, criterion_task, criterion_issue, criterion_spec or a relation code. */
public record LinkCommand(String operationKey, @Nullable String kind, @Nullable String a, @Nullable String b,
        String reason, @Nullable Boolean remove)
        implements WriteCommand {
}
