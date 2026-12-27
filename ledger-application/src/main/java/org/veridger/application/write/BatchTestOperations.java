// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.domain.rule.Channel;

/** Runs the operations of a batch that write test cases, their tags and the test scopes. */
@Component
@RequiredArgsConstructor
class BatchTestOperations {

    private final TestScopeOperation testScope;
    private final TestTagOperation testTag;
    private final TestCaseSaveOperation testCaseSave;

    WriteResult testScope(@Nullable String actor, String boundKey, BatchOpInput.TestScope t, String id, @Nullable BatchBuffer batch) {
        return testScope.run(actor, boundKey, Channel.AUTHOR,
                new TestScopeCommand(id, t.projectId(), t.entity(), t.id(), t.action(), t.milestoneId(),
                        t.milestone(), t.mode(), t.kind(), t.pattern(), t.selectorNo(), t.reason()), batch);
    }

    WriteResult testTag(@Nullable String actor, String boundKey, BatchOpInput.TestTag t, String id, @Nullable BatchBuffer batch) {
        return testTag.run(actor, boundKey, Channel.AUTHOR,
                new TestTagCommand(id, t.projectId(), t.action(), t.code(), t.name(), t.expectedVersion(), t.reason()),
                batch);
    }

    WriteResult testCaseSave(@Nullable String actor, String boundKey, BatchOpInput.TestCaseSave tc, String id, @Nullable BatchBuffer batch) {
        return testCaseSave.run(actor, boundKey, Channel.AUTHOR,
                new TestCaseSaveCommand(id, tc.projectId(), tc.id(), tc.expectedVersion(), tc.kind(), tc.title(), tc.summary(),
                        tc.purpose(), tc.preconditions(), tc.inputs(), tc.steps(), tc.expectedResult(),
                        tc.postconditions(), tc.environment(), tc.priority(), tc.tags(), tc.state(),
                        tc.milestoneIds(), tc.milestones(), tc.specIds(), tc.reason()), batch);
    }
}
