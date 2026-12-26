// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.write.WriteResult.AdrResult;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/**
 * The writes of architecture decision records: the {@code ledger_adr_save} of an agent, and the decision of the signed-in
 * owner at the admin console, which only moves the status (accept or reject a proposed record, deprecate an accepted one);
 * a record is written and superseded through MCP.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class AdrService {

    /** The moves the owner makes at the console; superseding needs the record that supersedes, so it stays with MCP. */
    public static final Set<AdrStatus> CONSOLE_TARGETS = Set.of(AdrStatus.ACCEPTED, AdrStatus.REJECTED,
            AdrStatus.DEPRECATED);

    private final AdrSaveOperation operation;

    public AdrResult save(@Nullable String actor, AdrSaveCommand command) {
        return operation.run(actor, Channel.AUTHOR, command);
    }

    /** The statuses the owner may move a record in {@code status} to at the console, in the order of the statuses. */
    public static List<AdrStatus> consoleTargets(AdrStatus status) {
        return status.next().stream().filter(CONSOLE_TARGETS::contains).toList();
    }

    /**
     * Moves the record to {@code to} as the owner, for {@code reason} (required).
     *
     * @param version the version the page was rendered with: a record that changed since is refused
     */
    public AdrResult change(OwnerIdentity owner, String operationKey, String id, @Nullable Long version,
            @Nullable String to, @Nullable String reason) {
        Objects.requireNonNull(owner);
        if (VisibleText.isBlank("to", to)) {
            throw ValidationException.invalid("to", ValidationReason.REQUIRED);
        }
        if (reason == null || VisibleText.token(reason).isEmpty()) {
            throw ValidationException.invalid("reason", ValidationReason.REQUIRED);
        }
        // a move to PROPOSED is refused by the rules of the status, one to SUPERSEDED for want of the superseding record
        AdrStatus target = Tokens.parse("to", to, AdrStatus.values());
        return operation.runAsConsole(new AdrSaveCommand(operationKey, id, version, null, null, null, null, null, null,
                null, null, target.name(), null, null, null, reason));
    }
}
