// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.Objects;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.write.ConsoleTestCaseOperation.BulkLinkResult;
import org.veridger.application.write.ConsoleTestCaseOperation.CreateCaseCommand;
import org.veridger.application.write.ConsoleTestCaseOperation.EditCaseCommand;
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.application.write.WriteResult.TestTagResult;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.TestTagAction;
import org.veridger.domain.rule.TestTagState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Console mutations for test cases and their tags, milestone links, and bulk linking/carry-over.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class ConsoleTestService {

    private static final String REASON_TAG = "Test case tag changed by the owner at the admin console";

    private final ConsoleTestCaseOperation cases;
    private final TestTagOperation tags;
    private final ReceiptService receipts;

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

    /** Moves the test scope of an issue or a task to another of its milestones. */
    public void moveScope(OwnerIdentity owner, HistoryEntity entity, String id, @Nullable String projectId,
            @Nullable String milestoneId, @Nullable String reason, String operationKey) {
        cases.moveScope(owner, entity, id, projectId, milestoneId, reason, operationKey);
    }

    /** Links all active test cases of a project to an active milestone. */
    public BulkLinkResult bulkLinkActiveCases(OwnerIdentity owner, String projectId, String milestoneId,
            String operationKey) {
        return linkOnce(operationKey, "LINK_ACTIVE_CASES", CanonicalPayload.Fields.empty().text("project_id", projectId)
                .text("milestone_id", milestoneId),
                () -> cases.bulkLinkActiveCases(owner, projectId, milestoneId, operationKey));
    }

    /** Links a test case to a specification that it checks, or takes the link of that number away. */
    public void changeCaseSpec(OwnerIdentity owner, @Nullable String caseId, @Nullable String specId, @Nullable Integer linkNo,
            boolean remove, String operationKey) {
        cases.changeSpecLink(owner, caseId, specId, linkNo, remove, operationKey);
    }

    /** Carries over active enabled test cases from one milestone to another active milestone. */
    public BulkLinkResult carryOverCases(OwnerIdentity owner, String projectId, String fromMilestoneId,
            String toMilestoneId, String operationKey) {
        return linkOnce(operationKey, "CARRY_OVER_CASES", CanonicalPayload.Fields.empty().text("project_id", projectId)
                .text("from_milestone_id", fromMilestoneId).text("to_milestone_id", toMilestoneId),
                () -> cases.carryOverCases(owner, projectId, fromMilestoneId, toMilestoneId, operationKey));
    }

    /** The same form sent again answers what it answered first and links nothing, whatever was linked or taken off since. */
    private BulkLinkResult linkOnce(String operationKey, String action, CanonicalPayload.Fields form,
            Supplier<BulkLinkResult> link) {
        return receipts.once(OperationKey.parse(operationKey), ReceiptOperation.LINK, CanonicalPayload.digest(action, form),
                AuthorId.OWNER, Channel.ADMIN, BulkLinkResult.class, link);
    }

    /** Makes a tag that the test cases of a project can carry. */
    public TestTagResult createTag(OwnerIdentity owner, @Nullable String projectId, @Nullable String code,
            @Nullable String name, String operationKey) {
        return changeTag(owner, TestTagAction.CREATE, projectId, code, name, null, operationKey);
    }

    /** Gives a tag another name; its code stays. */
    public TestTagResult renameTag(OwnerIdentity owner, @Nullable String projectId, @Nullable String code,
            @Nullable String name, @Nullable Long expectedVersion, String operationKey) {
        return changeTag(owner, TestTagAction.RENAME, projectId, code, name, expectedVersion, operationKey);
    }

    /** Retires a tag, or brings it back, as {@code state} says. */
    public TestTagResult changeTagState(OwnerIdentity owner, @Nullable String projectId, @Nullable String code,
            TestTagState state, @Nullable Long expectedVersion, String operationKey) {
        TestTagAction action = switch (state) {
            case ACTIVE -> TestTagAction.RESTORE;
            case RETIRED -> TestTagAction.RETIRE;
        };
        return changeTag(owner, action, projectId, code, null, expectedVersion, operationKey);
    }

    private TestTagResult changeTag(OwnerIdentity owner, TestTagAction action, @Nullable String projectId,
            @Nullable String code, @Nullable String name, @Nullable Long expectedVersion, String operationKey) {
        Objects.requireNonNull(owner);
        return tags.runAsConsole(new TestTagCommand(operationKey, projectId, action.token(), code, name, expectedVersion,
                REASON_TAG));
    }
}
