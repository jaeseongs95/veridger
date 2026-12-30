// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.database.repository.IdSearchQueryRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.VisibleText;

/**
 * The search of the console over every kind of record: first the records whose number contains the text, then those of the
 * keyword search of {@link SearchService} (issues, specifications, tasks and decision records, newest first) and, within one
 * project, its test cases by their texts; each record once.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class ConsoleSearchService {

    private static final int MAX_ITEMS = 20;
    private static final String TEST_CASE = "test_case";

    /** One found record. */
    public record Item(String entity, String id, String title, String state, String projectId) {
    }

    /** The found records; {@code more} when others match as well. */
    public record Result(List<Item> items, boolean more) {
    }

    private final IdSearchQueryRepository ids;
    private final SearchService search;
    private final TestCaseRepository testCases;

    /** The records that {@code q} finds, of one project or, when none is given, of every project. */
    public Result search(@Nullable String q, @Nullable String project) {
        String text = Texts.searchText(q);
        if (text == null) {
            throw ValidationException.invalid("q", ValidationReason.REQUIRED);
        }
        String of = VisibleText.text("project", project, false, true);
        Map<List<String>, Item> found = new LinkedHashMap<>();
        // one more than is shown tells whether others match
        ids.find(text, of, MaxRows.of(MAX_ITEMS + 1)).forEach(hit -> add(found,
                new Item(hit.entity(), hit.id(), hit.title(), hit.state(), hit.projectId())));
        Page<SearchService.Hit> hits = search.search(new SearchService.SearchQuery(of, null, List.of(text), null, null,
                null, null, MAX_ITEMS, null));
        hits.items().forEach(hit -> add(found,
                new Item(hit.entity(), hit.id(), hit.title(), hit.state(), hit.projectId())));
        boolean more = hits.truncated();
        if (of != null) {
            TestCaseRepository.CaseFilter filter = new TestCaseRepository.CaseFilter(null, List.of(), List.of(), List.of(), null,
                    List.of(),
                    false, text, false);
            List<TestCaseRepository.Case> cases = testCases.casePage(of, filter, 0L, MAX_ITEMS + 1);
            cases.forEach(testCase -> add(found, new Item(TEST_CASE, testCase.id(), testCase.title(),
                    testCase.state().token(), of)));
            more = more || cases.size() > MAX_ITEMS;
        }
        return new Result(found.values().stream().limit(MAX_ITEMS).toList(), more || found.size() > MAX_ITEMS);
    }

    /** Keeps the record at the place where it was found first. */
    private static void add(Map<List<String>, Item> found, Item item) {
        found.putIfAbsent(List.of(item.entity(), item.id()), item);
    }
}
