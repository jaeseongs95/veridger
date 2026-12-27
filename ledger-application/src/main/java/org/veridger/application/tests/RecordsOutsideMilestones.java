// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.application.tests.RecordChecks.Left;
import org.veridger.database.repository.AdrRepository;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.PurposeRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.domain.model.Adr;
import org.veridger.domain.model.IssueCase;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.PurposeState;
import org.veridger.domain.value.ProjectId;

/**
 * The records of a project that belong to no milestone: its decision records, work rules, purposes and observed cases of
 * issues. It reads in the transaction of its caller.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class RecordsOutsideMilestones {

    /** A record outside milestones as it is listed. */
    record Subject(String id, String title, String state) {
    }

    /** The records of one kind that are listed, and those that are left out. */
    record OfKind(List<Subject> records, List<Left> left) {
    }

    private final AdrRepository adrs;
    private final PurposeRepository purposes;
    private final IssueCaseRepository issueCases;
    private final WorkRuleReadRepository workRules;
    private final EntityLookupRepository lookup;

    /** The records of one of {@link RecordChecks#PROJECT_KINDS}; {@code linked} are those that a link names. */
    OfKind of(String project, HistoryEntity kind, Set<TestScopeRepository.Owner> linked) {
        return switch (kind) {
            case ADR -> decisions(project);
            case RULE -> rules(project, linked);
            case PURPOSE -> purposes(project);
            case ISSUE_CASE -> observedCases(project);
            default -> throw new IllegalStateException("not a kind outside milestones: " + kind);
        };
    }

    private OfKind decisions(String project) {
        List<Subject> listed = new ArrayList<>();
        List<Left> left = new ArrayList<>();
        for (Adr a : adrs.ofProject(ProjectId.of(project))) {
            if (AdrStatus.VALID.contains(a.status())) {
                listed.add(new Subject(a.id().value(), a.title(), a.status().name()));
            } else {
                left.add(new Left(a.id().value(), a.title(), a.status().name()));
            }
        }
        return new OfKind(listed, left);
    }

    /** The rules in effect in the project; a linked one that no longer is counts as left out. */
    private OfKind rules(String project, Set<TestScopeRepository.Owner> linked) {
        long revision = workRules.findHead(project).map(WorkRuleReadRepository.HeadRow::revNo).orElse(0L);
        List<Subject> listed = workRules.rulesOfProjectRev(project, revision).stream()
                .map(r -> new Subject(r.ruleId(), r.title(), "")).toList();
        Set<String> inEffect = new HashSet<>();
        listed.forEach(r -> inEffect.add(r.id()));
        List<Left> gone = linked.stream()
                .filter(o -> Objects.equals(o.entity(), HistoryEntity.RULE.name()) && !inEffect.contains(o.id()))
                .map(o -> new Left(o.id(), "", "")).toList();
        return new OfKind(listed, gone);
    }

    private OfKind purposes(String project) {
        List<Subject> listed = new ArrayList<>();
        List<Left> left = new ArrayList<>();
        for (PurposeRepository.Purpose p : purposes.ofProject(project)) {
            if (p.state() == PurposeState.RETIRED) {
                left.add(new Left(p.id(), p.text(), p.state().name()));
            } else {
                listed.add(new Subject(p.id(), p.text(), p.state().name()));
            }
        }
        return new OfKind(listed, left);
    }

    /** The observed cases of the issues of the project, each by the first line of what was observed and the state of its issue. */
    private OfKind observedCases(String project) {
        List<IssueCase> all = issueCases.ofProject(project);
        Map<String, String> states = new HashMap<>();
        lookup.findAny(all.stream().map(c -> c.issueId().value()).distinct().toList())
                .forEach(f -> states.put(f.row().id(), f.row().state()));
        List<Subject> listed = new ArrayList<>();
        List<Left> left = new ArrayList<>();
        for (IssueCase c : all) {
            String state = states.get(c.issueId().value());
            String id = Long.toString(c.id());
            String title = c.observation().lines().findFirst().orElse("");
            if (RecordChecks.LEFT_OUT.contains(state)) {
                left.add(new Left(id, title, state));
            } else {
                listed.add(new Subject(id, title, state));
            }
        }
        return new OfKind(listed, left);
    }
}
