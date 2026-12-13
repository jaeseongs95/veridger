// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.oauth;

import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOptions;
import org.veridger.cli.CliOutput;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.cli.database.CliLedger;
import org.veridger.cli.database.DatabaseBeans;
import org.veridger.cli.database.LedgerRefusals;

/**
 * {@code oauth-grant-revoke <family-id> | --all --reason=<text>}: revokes one active OAuth 2.1 token family or all
 * active token families immediately (local emergency recovery when the admin web is unreachable).
 */
@Component
public class OAuthGrantRevokeCommand implements Command {

    static final String ALL = "all";
    static final String REASON = "reason";

    private final ObjectProvider<CliLedger> ledger;
    private final CliOutput output;
    private final CliMessages messages;

    OAuthGrantRevokeCommand(ObjectProvider<CliLedger> ledger, CliOutput output, CliMessages messages) {
        this.ledger = ledger;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.OAUTH_GRANT_REVOKE;
    }

    @Override
    public Set<String> options() {
        return Set.of(ALL, REASON);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        boolean all = CliOptions.flag(arguments, ALL);
        if (all) {
            if (!operands.isEmpty()) {
                throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
            }
            String reason = CliOptions.required(arguments, REASON);
            CliLedger target = DatabaseBeans.require(ledger);
            int revoked = target.call(() -> target.oauth().revokeAllFamilies(reason, target.actor()));
            output.info(messages.get("oauth-grant-revoke.revoked-all", Integer.toString(revoked)));
            return;
        }
        if (arguments.containsOption(REASON)) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        if (operands.size() > 1) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String familyId = operands.getFirst();
        CliLedger target = DatabaseBeans.require(ledger);
        target.call(LedgerRefusals.Context.OAUTH_GRANT_REVOKE,
                () -> target.oauth().revokeTokenFamily(familyId, target.actor()));
        output.info(messages.get("oauth-grant-revoke.revoked", familyId.strip()));
    }
}
