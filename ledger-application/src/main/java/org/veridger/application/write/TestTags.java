// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.TestTagState;

/** The tags of a project as the writes of its test cases and test scopes use them. The callers hold the row of the project. */
@Component
@RequiredArgsConstructor
class TestTags {

    /** The most codes that a refusal lists; it tells the number of all of them too. */
    static final int LISTED_CODES = 50;

    private static final String TAGS_OF_PROJECT = "test_tag";

    /** The argument that gives the tags of a case, and the one that gives the tag of a scope rule. */
    private static final String CASE_FIELD = "tags";
    private static final String RULE_FIELD = "pattern";

    private final TestTagRepository tags;

    /** The codes of the tags that a case carries, in order. */
    Set<String> codesOf(String project, String caseId) {
        return codes(tagsOf(project, caseId));
    }

    /** The tags that a case carries, in the order of their name. */
    List<TestTagRepository.Tag> tagsOf(String project, String caseId) {
        return tags.tagsOfCases(project, List.of(caseId)).getOrDefault(caseId, List.of());
    }

    /**
     * The tags of these codes for a case that carries {@code held} now. A code that the project does not have is refused, and so is
     * a retired tag that the case does not carry yet.
     */
    List<TestTagRepository.Tag> forCase(String project, Collection<String> codes, Collection<TestTagRepository.Tag> held) {
        Map<String, TestTagRepository.Tag> found = tags.tags(project, codes);
        Set<String> kept = codes(held);
        for (String code : codes) {
            TestTagRepository.Tag tag = found.get(code);
            if (tag == null || tag.state() != TestTagState.ACTIVE && !kept.contains(code)) {
                throw notUsable(project, CASE_FIELD, code);
            }
        }
        return List.copyOf(found.values());
    }

    /** Refuses a code for a scope rule that is not one of an active tag of the project. */
    void requireForRule(String project, String code) {
        if (tags.find(project, code).filter(tag -> tag.state() == TestTagState.ACTIVE).isEmpty()) {
            throw notUsable(project, RULE_FIELD, code);
        }
    }

    private ValidationException notUsable(String project, String field, String code) {
        List<String> usable = tags.active(project).stream().map(TestTagRepository.Tag::code).toList();
        List<String> listed = List.copyOf(usable.subList(0, Math.min(usable.size(), LISTED_CODES)));
        String text = listed.isEmpty() ? "-" : String.join(", ", listed);
        String shown = listed.size() == usable.size() ? text : text + ", ... (" + usable.size() + ")";
        return new ValidationException(ValidationCode.CODE_INVALID, List.of(field, code, TAGS_OF_PROJECT, shown),
                List.of(new ValidationIssue(field, ValidationReason.NOT_ACTIVE_CODE, List.of(), listed)),
                Map.of("valid", listed, "validCount", List.of(Integer.toString(usable.size()))), null);
    }

    /** Gives a case the tags {@code after} in place of {@code before}. */
    void change(String project, String caseId, Collection<TestTagRepository.Tag> before,
            Collection<TestTagRepository.Tag> after) {
        Set<String> had = codes(before);
        Set<String> has = codes(after);
        tags.detach(had.stream().filter(code -> !has.contains(code))
                .map(code -> new TestTagRepository.CaseTag(project, caseId, code)).toList());
        tags.attach(has.stream().filter(code -> !had.contains(code))
                .map(code -> new TestTagRepository.CaseTag(project, caseId, code)).toList());
    }

    static Set<String> codes(Collection<TestTagRepository.Tag> tags) {
        return tags.stream().map(TestTagRepository.Tag::code).collect(Collectors.toCollection(TreeSet::new));
    }

    /**
     * The tags as the history of a case shows them: their names now, sorted and joined with commas; {@code null} for none. A name
     * that holds a comma or a quotation mark stands in quotation marks, with its own ones doubled, so the text tells one tag
     * {@code a,b} from the two tags {@code a} and {@code b}.
     */
    static @Nullable String names(Collection<TestTagRepository.Tag> tags) {
        return tags.isEmpty() ? null : tags.stream().map(TestTagRepository.Tag::name).sorted()
                .map(name -> name.contains(",") || name.contains("\"") ? "\"" + name.replace("\"", "\"\"") + "\"" : name)
                .collect(Collectors.joining(","));
    }
}
