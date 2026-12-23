// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.IssueId;

/**
 * The columns an issue list shows. {@code owner} is the assigned owner of the issue, null when none is assigned.
 */
public record IssueSummary(IssueId id, String title, CodeValue category, CodeValue severity, IssueStatus status,
        @Nullable IssueId mergedInto, @Nullable String owner, long version, Instant createdAt, Instant updatedAt) {
}
