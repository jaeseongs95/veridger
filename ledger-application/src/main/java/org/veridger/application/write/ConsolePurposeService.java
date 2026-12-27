// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.rule.PurposeAction;
import org.veridger.domain.value.OwnerIdentity;

/**
 * The owner's decisions on the purposes of a project at the admin console: confirming a proposal, refusing it, retiring a confirmed
 * purpose. Each is one history row of the purpose and one row of the owner's audit trail.
 */
@Service
@RequiredArgsConstructor
public class ConsolePurposeService {

    private static final String REASON = "the owner decided in the admin web";

    private final PurposeOperation purposes;
    private final OwnerAuditWriter audit;

    /** Takes {@code action} on the purpose of version {@code expectedVersion}. */
    @Transactional
    public WriteResult.PurposeResult decide(OwnerIdentity owner, @Nullable String projectId, @Nullable String id,
            PurposeAction action, @Nullable Long expectedVersion, String operationKey) {
        WriteOperation.Answer<WriteResult.PurposeResult> answer = purposes.answerAsConsole(
                new PurposeCommand(operationKey, projectId, action.token(), id, null, expectedVersion, REASON));
        if (!answer.replayed()) {
            audit.record(owner, OwnerAction.PURPOSE_DECIDE, answer.result().id(), action.token());
        }
        return answer.result();
    }
}
