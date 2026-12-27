// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.database.repository.InLists;
import org.veridger.database.repository.LinkedTestRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TestCaseRepository;
import java.util.HashMap;
import java.util.Objects;
import org.veridger.domain.model.Spec;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.rule.TestTagState;
import org.veridger.domain.value.IdOrder;
import org.veridger.domain.value.SpecId;

/** What the pages of the test cases show of a case and around it: its test, its tags, its specifications and who needs it met. */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class TestCaseViews {

    /** One tag that a case can be given on its form: an active one, or a retired one that the case has. */
    public record TagChoiceView(String code, String name, boolean retired, boolean chosen) {
    }

    /** One milestone chip linked to a case. */
    public record CaseMilestoneView(String milestoneId, String milestoneName, boolean disabled, long linkedSeq) {
    }

    /** The test that checks a case, as the last sync of its suite gave it. */
    public record CaseTestView(String name, String suite, @Nullable String framework, @Nullable String path,
            boolean disabled) {
    }

    /**
     * One link of a specification to a case that checks it: the specification, the number of the link, and the item of its
     * acceptance criteria that the case checks as the link names it (null for the whole specification).
     */
    public record CaseSpecView(String id, String title, String status, int linkNo, @Nullable String itemText) {
    }

    /** One catalog case row (used in both list and detail views); {@code test} is null when no test is linked to it. */
    public record CaseItemView(String id, String projectId, String kindCode, long caseNo, String title,
            @Nullable String summary, String purpose,
            @Nullable String preconditions, @Nullable String inputs, @Nullable String steps,
            @Nullable String expectedResult, @Nullable String postconditions, @Nullable String environment,
            @Nullable String priority, @Nullable CaseTestView test, List<String> tags, @Nullable String priorId,
            String state, long version, List<CaseMilestoneView> milestones, String createdBy, Instant createdAt,
            String updatedBy, Instant updatedAt) {
    }

    /** One issue or task whose scope includes a case. */
    public record CaseScopeOwnerView(String entity, String id) {
    }

    private final LinkedTestRepository linkedTests;
    private final TestTagRepository testTags;
    private final SpecRepository specs;
    private final TestScopeRepository scopes;

    /** The test that checks each of the cases. */
    Map<String, LinkedTestRepository.LinkedTest> testsOf(String project, List<String> caseIds) {
        return linkedTests.ofCases(project, caseIds);
    }

    /** The tags of each of the cases. */
    Map<String, List<TestTagRepository.Tag>> tagsOf(String project, List<String> caseIds) {
        return testTags.tagsOfCases(project, caseIds);
    }

    /** The issues and tasks whose test scope takes the case in, at most {@code limit}. */
    List<CaseScopeOwnerView> scopeOwners(String project, String caseId, int limit) {
        return scopes.ownersOfCase(project, caseId, limit).stream()
                .map(o -> new CaseScopeOwnerView(o.entity().toLowerCase(Locale.ROOT), o.id())).toList();
    }

    static CaseItemView caseView(TestCaseRepository.Case c, List<TestCaseRepository.CaseMilestone> linked,
            Map<String, String> milestoneNames, LinkedTestRepository.@Nullable LinkedTest test,
            List<TestTagRepository.Tag> tags) {
        List<CaseMilestoneView> msViews = linked.stream()
                .map(m -> new CaseMilestoneView(m.milestoneId(),
                        milestoneNames.getOrDefault(m.milestoneId(), m.milestoneId()), m.disabled(), m.linkedSeq()))
                .toList();
        return new CaseItemView(c.id(), c.projectId(), c.kindCode(), c.caseNo(), c.title(), c.summary(), c.purpose(),
                c.preconditions(), c.inputs(), c.steps(), c.expectedResult(), c.postconditions(), c.environment(),
                c.priority() == null ? null : c.priority().token(),
                test == null ? null : new CaseTestView(test.testName(), test.suite(), test.framework(),
                        test.sourcePath(), test.disabled()),
                tags.stream().map(TestTagRepository.Tag::name).toList(), c.priorId(), c.state().token(),
                c.version(), msViews, c.createdBy(), c.createdAt(), c.updatedBy(), c.updatedAt());
    }

    /** The links of specifications to a case, in the order of the ids of the specifications and of the links. */
    List<CaseSpecView> specs(String project, String caseId) {
        List<TestScopeRepository.Link> links = scopes.linksOfCases(project, List.of(caseId)).stream()
                .filter(l -> Objects.equals(l.ownerEntity(), HistoryEntity.SPEC.name())).toList();
        Map<String, Spec> found = new HashMap<>();
        InLists.read(links.stream().map(l -> SpecId.of(l.ownerId())).distinct().toList(), specs::findByIdIn)
                .forEach(s -> found.put(s.id().value(), s));
        return links.stream().filter(l -> found.containsKey(l.ownerId())).map(l -> {
            Spec s = found.get(l.ownerId());
            return new CaseSpecView(s.id().value(), s.title(), s.status().name(), l.linkNo(), l.itemText());
        }).sorted(Comparator.comparing(CaseSpecView::id, IdOrder.BY_NUMBER).thenComparingInt(CaseSpecView::linkNo)).toList();
    }

    /**
     * The tags that the form of a case offers: the active tags of the project and those the case has ({@code held}), the ones
     * that are {@code chosen} first, so that they are seen among some hundred.
     */
    List<TagChoiceView> tagChoices(String project, List<TestTagRepository.Tag> held,
            @Nullable List<String> chosen) {
        Map<String, TestTagRepository.Tag> offered = new TreeMap<>();
        testTags.active(project).forEach(tag -> offered.put(tag.code(), tag));
        held.forEach(tag -> offered.put(tag.code(), tag));
        Set<String> picked = chosen == null ? Set.of() : new HashSet<>(chosen);
        return offered.values().stream()
                .map(tag -> new TagChoiceView(tag.code(), tag.name(), tag.state() == TestTagState.RETIRED,
                        picked.contains(tag.code())))
                .sorted(Comparator.comparing(TagChoiceView::chosen).reversed()).toList();
    }
}
