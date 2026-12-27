// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.read.DetailService.CaseView;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.InLists;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.MergeChainRepository;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueCase;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.ProjectId;

/** Reads the observations of issues together with those of the issues that were merged into them. */
@Component
@RequiredArgsConstructor
class IssueObservations {

    private final IssueRepository issues;
    private final IssueCaseRepository cases;
    private final MergeChainRepository mergeChain;
    private final HistoryQueryRepository historyQueries;

    /**
     * The cases of each issue, with those of the issues merged into it: the merge chains of all the roots are followed
     * level by level at once, and the cases, the merged issues and the attachments of the cases are read once for all of
     * them. Each list is sorted by the observed instant (the instant of a merged symptom is its creation), the case id
     * and the issue.
     */
    Map<String, List<CaseView>> of(List<Issue> roots, @Nullable Set<ProjectId> allowedProjects) {
        List<IssueId> rootIds = roots.stream().map(Issue::id).toList();
        Map<IssueId, Set<IssueId>> chains = mergeChain.mergedIntoEach(rootIds);
        Set<IssueId> sources = new LinkedHashSet<>(rootIds);
        chains.values().forEach(sources::addAll);
        Map<IssueId, Issue> known = new HashMap<>();
        roots.forEach(root -> known.put(root.id(), root));
        List<IssueId> merged = sources.stream().filter(source -> !known.containsKey(source)).toList();
        InLists.read(merged, issues::findByIdIn).forEach(issue -> known.put(issue.id(), issue));
        if (allowedProjects != null) {
            sources.removeIf(source -> {
                Issue issue = known.get(source);
                return issue == null || !allowedProjects.contains(issue.projectId());
            });
        }
        Map<IssueId, List<IssueCase>> observations = new HashMap<>();
        List<String> caseKeys = new ArrayList<>();
        for (IssueCase observed : InLists.read(sources, cases::findByIssueIdInOrderById)) {
            observations.computeIfAbsent(observed.issueId(), _ -> new ArrayList<>()).add(observed);
            caseKeys.add(observed.issueId().value() + "|" + observed.id());
        }
        Map<String, String> attachments = historyQueries.caseAttachments(caseKeys);
        Map<String, List<CaseView>> out = new HashMap<>();
        for (Issue root : roots) {
            List<CaseView> views = new ArrayList<>();
            List<IssueId> own = new ArrayList<>(List.of(root.id()));
            for (IssueId chained : chains.get(root.id())) {
                if (sources.contains(chained)) {
                    own.add(chained);
                }
            }
            for (IssueId source : own) {
                for (IssueCase c : observations.getOrDefault(source, List.of())) {
                    views.add(new CaseView("case", source.value(), c.id(), c.observation(), c.evidence(),
                            c.sourceQuote(), c.observedAt(), c.recordedBy().value(), c.recordedAt(),
                            attachments.get(source.value() + "|" + c.id())));
                }
                if (!Objects.equals(source, root.id())) {
                    Issue mergedIssue = Optional.ofNullable(known.get(source)).orElseThrow();
                    views.add(new CaseView("merged_symptom", source.value(), null,
                            Texts.orEmpty(mergedIssue.symptom()), null, null, null, null, mergedIssue.createdAt(),
                            null));
                }
            }
            views.sort(Comparator.comparing((CaseView c) -> c.observedAt() != null ? c.observedAt() : c.at())
                    .thenComparing(c -> c.caseId() == null ? Long.MIN_VALUE : c.caseId())
                    .thenComparing(CaseView::issue));
            out.put(root.id().value(), views);
        }
        return out;
    }
}
