// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.value.IssueId;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Spring Data fragment implementation of {@link IssueMergeGuard}. */
public class IssueMergeGuardImpl implements IssueMergeGuard {

    private final JdbcClient jdbc;

    public IssueMergeGuardImpl(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean pinRow(IssueId id) {
        return jdbc.sql("UPDATE issue SET status = status WHERE id = :id")
                .param("id", id.value()).update() == 1;
    }

    @Override
    public boolean guardMergeSource(IssueId id) {
        return jdbc.sql("UPDATE issue SET status = status WHERE id = :id AND status <> :merged")
                .param("id", id.value()).param("merged", IssueStatus.MERGED.name()).update() == 1;
    }

    @Override
    public boolean guardMergeTarget(IssueId id) {
        return jdbc.sql("UPDATE issue SET status = status WHERE id = :id AND status NOT IN (:merged, :verified)")
                .param("id", id.value()).param("merged", IssueStatus.MERGED.name())
                .param("verified", IssueStatus.VERIFIED.name()).update() == 1;
    }

    @Override
    public boolean guardVerifyCandidate(IssueId id) {
        return inStatus(id, IssueStatus.RESOLVED);
    }

    @Override
    public boolean guardReturnedCandidate(IssueId id) {
        return inStatus(id, IssueStatus.OPEN);
    }

    private boolean inStatus(IssueId id, IssueStatus status) {
        return jdbc.sql("UPDATE issue SET status = status WHERE id = :id AND status = :status")
                .param("id", id.value()).param("status", status.name()).update() == 1;
    }
}
