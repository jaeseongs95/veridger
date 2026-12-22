// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.write.ConsoleTestCaseOperation.BulkLinkResult;
import org.veridger.application.write.ConsoleTestCaseOperation.CreateCaseCommand;
import org.veridger.application.write.ConsoleTestCaseOperation.EditCaseCommand;
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.application.write.WriteResult.TestTagResult;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.TestTagState;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Console mutations for test cases and their tags, milestone links, bulk linking/carry-over, and test case waiver decisions.
 */
@Service
@Transactional
public class ConsoleTestService {

    private static final String REASON_TAG = "Test case tag changed by the owner at the admin console";

    private final TestReviewOperation review;
    private final ConsoleTestCaseOperation cases;
    private final TestTagOperation tags;

    public ConsoleTestService(TestReviewOperation review, ConsoleTestCaseOperation cases, TestTagOperation tags) {
        this.review = review;
        this.cases = cases;
        this.tags = tags;
    }

    /** Approves or rejects a requested test case waiver as the signed-in owner (reviewer channel). */
    public TransitionResult decideWaiver(OwnerIdentity owner, String operationKey, @Nullable String waiverId,
            @Nullable String decision, @Nullable Long expectedVersion, @Nullable String reason) {
        Objects.requireNonNull(owner);
        requireDecisionInputs(decision, reason);
        return review.runAsConsole(new TransitionCommand(operationKey, TestReviewOperation.WAIVER, waiverId, expectedVersion,
                decision, Objects.requireNonNull(reason), ConsoleTransitionService.EVIDENCE_PREFIX + owner.value(),
                null, null, null));
    }

    /** Creates a new test case in a project's catalog (and optionally links it to active milestones). */
    public TestCaseSaveResult createCase(OwnerIdentity owner, CreateCaseCommand command) {
        return cases.create(owner, command);
    }

    /** Updates an existing test case from the admin console. */
    public TestCaseSaveResult editCase(OwnerIdentity owner, EditCaseCommand command) {
        return cases.edit(owner, command);
    }

    /** Links or unlinks a test case and a milestone. */
    public void changeCaseMilestone(OwnerIdentity owner, @Nullable String caseId, @Nullable String milestoneId,
            boolean remove, String operationKey) {
        cases.changeMilestoneLink(owner, caseId, milestoneId, remove, operationKey);
    }

    /** Links all active test cases of a project to an active milestone. */
    public BulkLinkResult bulkLinkActiveCases(OwnerIdentity owner, String projectId, String milestoneId,
            String operationKey) {
        return cases.bulkLinkActiveCases(owner, projectId, milestoneId, operationKey);
    }

    /** Links or unlinks a test case and a specification that it checks. */
    public void changeCaseSpec(OwnerIdentity owner, @Nullable String caseId, @Nullable String specId, boolean remove,
            String operationKey) {
        cases.changeSpecLink(owner, caseId, specId, remove, operationKey);
    }

    /** Carries over active enabled test cases from one milestone to another active milestone. */
    public BulkLinkResult carryOverCases(OwnerIdentity owner, String projectId, String fromMilestoneId,
            String toMilestoneId, String operationKey) {
        return cases.carryOverCases(owner, projectId, fromMilestoneId, toMilestoneId, operationKey);
    }

    /** Makes a tag that the test cases of a project can carry. */
    public TestTagResult createTag(OwnerIdentity owner, @Nullable String projectId, @Nullable String code,
            @Nullable String name, String operationKey) {
        return changeTag(owner, TestTagOperation.Action.CREATE, projectId, code, name, null, operationKey);
    }

    /** Gives a tag another name; its code stays. */
    public TestTagResult renameTag(OwnerIdentity owner, @Nullable String projectId, @Nullable String code,
            @Nullable String name, @Nullable Long expectedVersion, String operationKey) {
        return changeTag(owner, TestTagOperation.Action.RENAME, projectId, code, name, expectedVersion, operationKey);
    }

    /** Retires a tag, or brings it back, as {@code state} says. */
    public TestTagResult changeTagState(OwnerIdentity owner, @Nullable String projectId, @Nullable String code,
            TestTagState state, @Nullable Long expectedVersion, String operationKey) {
        TestTagOperation.Action action = switch (state) {
            case ACTIVE -> TestTagOperation.Action.RESTORE;
            case RETIRED -> TestTagOperation.Action.RETIRE;
        };
        return changeTag(owner, action, projectId, code, null, expectedVersion, operationKey);
    }

    private TestTagResult changeTag(OwnerIdentity owner, TestTagOperation.Action action, @Nullable String projectId,
            @Nullable String code, @Nullable String name, @Nullable Long expectedVersion, String operationKey) {
        Objects.requireNonNull(owner);
        return tags.runAsConsole(new TestTagCommand(operationKey, projectId, action.token(), code, name, expectedVersion,
                REASON_TAG));
    }

    private static void requireDecisionInputs(@Nullable String decision, @Nullable String reason) {
        if (decision == null || decision.isBlank()) {
            throw ValidationException.invalid("to", ValidationReason.REQUIRED);
        }
        if (reason == null || reason.isBlank()) {
            throw ValidationException.invalid("reason", ValidationReason.REQUIRED);
        }
    }
}
