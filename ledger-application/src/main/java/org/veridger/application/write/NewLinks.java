// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.tests.RecordItems;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;

/** The link that an added change makes, once what it names is there. */
@Component
@RequiredArgsConstructor
class NewLinks {

    private final WriteTools tools;
    private final TestCaseRepository cases;
    private final TestTags tags;
    private final TestScopeRepository scopes;

    /** The link that an added change makes; for a record without a test scope, an equal link that it has changes nothing. */
    TestScopeRepository.Link of(WriteContext ctx, TestLinkOperation.Subject subject, List<TestScopeRepository.Link> current,
            TestLinkOperation.Change change, @Nullable String milestoneId) {
        String project = subject.project().value();
        String pattern = Objects.requireNonNull(change.pattern());
        TestPatternKind kind = Objects.requireNonNull(change.kind());
        TestSelectorMode mode = Objects.requireNonNull(change.mode());
        if (kind == TestPatternKind.CASE && cases.findCase(project, pattern).isEmpty()) {
            throw Rows.notFound("test_case", pattern);
        }
        if (kind == TestPatternKind.TAG) {
            tags.requireForRule(project, pattern);
        }
        RecordItems.Item item = change.item() == null ? null : TestLinkOperation.item(subject, change.item());
        String itemKey = item == null ? null : item.key();
        // a rule of a test scope may be given twice, and a case stays in the scope until every rule that holds it is gone; a link
        // of another record names one case, which it names once
        if (!subject.kind().judged() && current.stream().anyMatch(l -> l.mode() == mode && l.kind() == kind
                && Objects.equals(l.pattern(), pattern) && Objects.equals(l.itemKey(), itemKey))) {
            throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
        }
        TestScopeRepository.Owner owner = subject.owner();
        return new TestScopeRepository.Link(project, owner.entity(), owner.id(), scopes.nextLinkNo(project, owner),
                milestoneId, mode, kind, pattern, itemKey, item == null ? null : item.text(), null, subject.ruleVerNo(),
                ctx.author().value(), tools.now());
    }
}
