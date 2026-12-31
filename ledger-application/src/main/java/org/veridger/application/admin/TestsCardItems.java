// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.TestsCards.ItemView;
import org.veridger.application.tests.RecordChecks;
import org.veridger.application.tests.RecordItems;
import org.veridger.application.tests.RecordTexts;
import org.veridger.database.repository.TestItemRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;

/** The items of the text of a record on its tests card. It reads in the transaction of its caller. */
@Component
@RequiredArgsConstructor
public class TestsCardItems {

    private final TestItemRepository testItems;
    private final RecordTexts texts;
    private final RecordChecks checks;
    private final RecordItems recordItems;

    /** The items of one record: the keys of those in its text now, how each stands, and the texts of those it lost. */
    record OfRecord(Set<String> keys, List<ItemView> items, List<String> dropped) {
    }

    OfRecord of(HistoryEntity entity, String id, String projectId, TestScopeRepository.Owner owner,
            List<TestScopeRepository.Link> links) {
        List<RecordItems.Item> parts = recordItems.of(texts.of(entity, List.of(id)).values().stream().findFirst().orElse(null));
        Set<String> keys = parts.stream().map(RecordItems.Item::key).collect(Collectors.toUnmodifiableSet());
        List<List<String>> casesOfItems = parts.stream().map(i -> links.stream()
                .filter(l -> Objects.equals(i.key(), l.itemKey()) && l.kind() == TestPatternKind.CASE
                        && l.mode() == TestSelectorMode.INCLUDE)
                .map(TestScopeRepository.Link::pattern).toList()).toList();
        List<RecordChecks.ItemStanding> standings = checks.itemStandings(projectId, entity, id, casesOfItems);
        List<ItemView> items = IntStream.range(0, parts.size()).mapToObj(i -> new ItemView(parts.get(i).no(), parts.get(i).text(),
                casesOfItems.get(i), standings.get(i))).toList();
        List<String> dropped = entity == HistoryEntity.ISSUE ? List.of()
                : testItems.dropsOf(owner).stream().map(TestItemRepository.Change::text).toList();
        return new OfRecord(keys, items, dropped);
    }
}
