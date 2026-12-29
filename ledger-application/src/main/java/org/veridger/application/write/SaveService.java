// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.TextRule;

/** Create or edit an issue, specification, or task through the author channel. */
@Service
@Transactional
@RequiredArgsConstructor
public class SaveService {

    private final SaveOperation operation;

    public SaveResult save(@Nullable String actor, SaveCommand command) {
        return operation.run(actor, Channel.AUTHOR, command);
    }

    public SaveResult createForMilestone(OwnerIdentity owner, SaveCommand command, String milestoneName) {
        if (!command.isCreate()) {
            throw ValidationException.invalid("milestone", ValidationReason.EXISTS_ONLY_FOR, ErrorPhrase.ACTION_CREATE.text());
        }
        TextRule.MILESTONE_NAME.required(milestoneName);
        Objects.requireNonNull(owner);
        return operation.runAsOwner(command);
    }
}
