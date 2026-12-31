// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.read.TestReadService.ItemRow;
import org.veridger.application.read.TestReadService.LinkRow;
import org.veridger.application.read.TestReadService.LinksRow;
import org.veridger.application.tests.RecordChecks;
import org.veridger.application.tests.RecordEvidence;
import org.veridger.application.tests.RecordItems;
import org.veridger.application.write.TestGate;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.PurposeRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.model.IssueCase;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.value.PurposeId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.workrule.WorkRuleId;

/**
 * Reads the links of a record to the test cases that check it ({@code ledger_tests view=links}): the record is an issue, a task, a
 * specification, an observed case of an issue (by its number), a decision record or a work rule. A specification and a task are read
 * with their items and the cases that check each; an issue and a task with where the cases of their test scope stand.
 */
@Component
@RequiredArgsConstructor
class LinkReads {

    /** The links of a record and, for an issue or a task, the standing of each case of its test scope. */
    record Links(LinksRow row, Map<String, TestStanding> standings) {
    }

    private static final Pattern CASE_NUMBER = Pattern.compile("[1-9][0-9]{0,18}");

    private final TestScopeRepository scopes;
    private final TestGate testGate;
    private final EntityLookupRepository lookup;
    private final IssueCaseRepository issueCases;
    private final SpecRepository specs;
    private final TaskRepository tasks;
    private final PurposeRepository purposes;
    private final RecordChecks checks;
    private final RecordEvidence evidence;
    private final RecordItems recordItems;

    Links of(String project, String id) {
        TestScopeRepository.Owner owner = owner(project, id);
        HistoryEntity entity = HistoryEntity.valueOf(owner.entity());
        List<TestScopeRepository.Link> links = scopes.links(project, owner);
        List<RecordItems.Item> items = switch (entity) {
            case SPEC -> recordItems.of(specs.findById(SpecId.of(owner.id())).map(Spec::acceptanceCriteria).orElse(null));
            case TASK -> recordItems.of(tasks.findById(TaskId.of(owner.id())).map(Task::successCondition).orElse(null));
            default -> List.of();
        };
        List<LinkRow> rows = new ArrayList<>(links.size());
        Map<String, List<String>> casesOf = new LinkedHashMap<>();
        items.forEach(item -> casesOf.put(item.key(), new ArrayList<>()));
        for (TestScopeRepository.Link l : links) {
            RecordItems.Item item = l.itemKey() == null ? null : RecordItems.keyed(items, l.itemKey()).orElse(null);
            boolean recheck = l.itemKey() != null && item == null;
            rows.add(new LinkRow(l.linkNo(), l.mode().name(), l.kind().name(), l.pattern(), item == null ? null : item.no(),
                    item == null ? l.itemText() : item.text(), l.carriedFrom() != null, recheck, l.linkedBy(), l.linkedAt()));
            if (item != null && l.kind() == TestPatternKind.CASE && l.mode() == TestSelectorMode.INCLUDE) {
                casesOf.get(item.key()).add(l.pattern());
            }
        }
        List<RecordChecks.ItemStanding> standings = checks.itemStandings(project, entity, owner.id(),
                items.stream().map(item -> casesOf.get(item.key())).toList());
        List<ItemRow> itemRows = IntStream.range(0, items.size()).mapToObj(i -> new ItemRow(items.get(i).no(), items.get(i).text(),
                List.copyOf(casesOf.get(items.get(i).key())), standings.get(i))).toList();
        String milestoneId = links.isEmpty() ? null : links.getFirst().milestoneId();
        return new Links(new LinksRow(entity.token(), owner.id(), milestoneId, rows, itemRows,
                evidence.lastResultsOfRecord(project, entity, owner.id())),
                milestoneId == null ? Map.of() : testGate.standingsOf(owner, project, milestoneId));
    }

    /** The record of {@code id} in the project, by the form of the id; none of the project is refused as not found. */
    private TestScopeRepository.Owner owner(String project, String id) {
        if (CASE_NUMBER.matcher(id).matches()) {
            return issueCases.findById(Long.valueOf(id)).map(IssueCase::issueId)
                    .flatMap(issue -> found(project, issue.value()))
                    .map(_ -> new TestScopeRepository.Owner(HistoryEntity.ISSUE_CASE.name(), id))
                    .orElseThrow(() -> notFound(id));
        }
        return found(project, id).map(record -> new TestScopeRepository.Owner(record.entity().name(), record.row().id()))
                .orElseGet(() -> ownerOfAnotherKind(project, id));
    }

    /** A purpose of the project, or a work rule, which is of the rule set of the project and has no project of its own. */
    private TestScopeRepository.Owner ownerOfAnotherKind(String project, String id) {
        if (PurposeId.FORMAT.matcher(id).matches()) {
            return purposes.find(id).filter(p -> Objects.equals(p.projectId(), project))
                    .map(p -> new TestScopeRepository.Owner(HistoryEntity.PURPOSE.name(), p.id()))
                    .orElseThrow(() -> notFound(id));
        }
        if (WorkRuleId.FORMAT.matcher(id).matches()) {
            return new TestScopeRepository.Owner(HistoryEntity.RULE.name(), WorkRuleId.of(id).value());
        }
        throw notFound(id);
    }

    private Optional<EntityLookupRepository.TypedFound> found(String project, @Nullable String id) {
        return lookup.findAny(List.of(Objects.requireNonNull(id))).stream()
                .filter(f -> Objects.equals(f.row().projectId(), project)).findFirst();
    }

    private static LookupException notFound(String id) {
        return new LookupException(LookupCode.NOT_FOUND, List.of("test_link", id));
    }
}
