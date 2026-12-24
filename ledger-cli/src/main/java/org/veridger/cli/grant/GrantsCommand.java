// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.grant;

import java.util.List;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOutput;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.cli.database.CliLedger;
import org.veridger.cli.database.DatabaseBeans;
import org.veridger.domain.model.SessionGrant;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;

/**
 * {@code grants [<author>]}: lists the live grants (not revoked, not expired) of one author or of every author, ordered by
 * author, project and scope: one line each with the author, the project, the scope, the expiry (UTC, ending in
 * {@code Z}, or "never") and the note.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class GrantsCommand implements Command {

    private final ObjectProvider<CliLedger> ledger;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public CliCommand name() {
        return CliCommand.GRANTS;
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (operands.size() > 1) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        CliLedger target = DatabaseBeans.require(ledger);
        List<SessionGrant> live = target.call(() -> operands.isEmpty() ? target.grants().liveAll()
                : target.grants().live(operands.getFirst()));
        if (live.isEmpty()) {
            output.info(messages.get("grants.none"));
            return;
        }
        for (SessionGrant grant : live) {
            output.info(messages.get("grants.line", grant.authorId().value(), grant.projectId().value(),
                    grant.scope().token(), grant.expiresAt() == null ? messages.get("grant.never")
                            : grant.expiresAt().toString(),
                    grant.note() == null ? "" : grant.note()));
        }
    }
}
