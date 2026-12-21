// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.ProjectId;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The detail of an issue, specification or task with its verification state, read in one transaction: the reads of
 * {@code ledger_issue}, {@code ledger_spec} and {@code ledger_task}, so the tool calls one service method.
 */
@Service
@Transactional(readOnly = true)
public class VerifiedDetailService {

    /** The newest verification records a detail lists. */
    public static final int RECENT = 5;

    public record Issue(DetailService.IssueDetail detail, VerificationReadService.ForTarget verification) {
    }

    public record Spec(DetailService.SpecDetail detail, VerificationReadService.ForTarget verification) {
    }

    public record Task(DetailService.TaskDetail detail, VerificationReadService.ForTarget verification) {
    }

    private final DetailService details;
    private final VerificationReadService verifications;

    public VerifiedDetailService(DetailService details, VerificationReadService verifications) {
        this.details = details;
        this.verifications = verifications;
    }

    public Issue issue(String rawId) {
        return issue(rawId, null);
    }

    public Issue issue(String rawId, @Nullable Set<ProjectId> allowedProjects) {
        DetailService.IssueDetail detail = details.issue(rawId, allowedProjects);
        return new Issue(detail, verifications.forTarget(HistoryEntity.ISSUE, detail.id(), detail.projectId(), RECENT));
    }

    public Spec spec(String rawId) {
        return spec(rawId, null);
    }

    public Spec spec(String rawId, @Nullable Set<ProjectId> allowedProjects) {
        DetailService.SpecDetail detail = details.spec(rawId, allowedProjects);
        return new Spec(detail, verifications.forTarget(HistoryEntity.SPEC, detail.id(), detail.projectId(), RECENT));
    }

    public Task task(String rawId) {
        return task(rawId, null);
    }

    public Task task(String rawId, @Nullable Set<ProjectId> allowedProjects) {
        DetailService.TaskDetail detail = details.task(rawId, allowedProjects);
        return new Task(detail, verifications.forTarget(HistoryEntity.TASK, detail.id(), detail.projectId(), RECENT));
    }
}
