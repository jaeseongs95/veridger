// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.application.read.TestReadService.ScopeRow;
import org.veridger.application.read.TestReadService.SelectorRow;
import org.veridger.application.write.TestGate;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestStanding;

/** Reads the test scope of an issue or a task: its selectors and how the cases that they choose stand. */
@Component
@RequiredArgsConstructor
class ScopeReads {

    /** The selectors of a scope and the standing of each case in it; no case while it has no selector. */
    record Scope(ScopeRow row, Map<String, TestStanding> standings) {
    }

    private final TestScopeRepository scopes;
    private final TestGate testGate;
    private final EntityLookupRepository lookup;

    Scope of(String project, String id) {
        EntityLookupRepository.TypedFound owner = lookup.findAny(List.of(id)).stream()
                .filter(f -> f.entity() == HistoryEntity.ISSUE || f.entity() == HistoryEntity.TASK)
                .filter(f -> Objects.equals(f.row().projectId(), project)).findFirst()
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_scope", id)));
        TestScopeRepository.Owner key = new TestScopeRepository.Owner(owner.entity().name(), owner.row().id());
        List<TestScopeRepository.Selector> selectors = scopes.selectors(key);
        String milestoneId = selectors.isEmpty() ? null : selectors.getFirst().milestoneId();
        return new Scope(new ScopeRow(owner.entity().token(), owner.row().id(), milestoneId, selectors.stream()
                .map(s -> new SelectorRow(s.selectorNo(), s.mode().name(), s.kind().name(), s.pattern(), s.createdBy(),
                        s.createdAt()))
                .toList()),
                milestoneId == null ? Map.of() : testGate.standingsOf(key, project, milestoneId));
    }
}
