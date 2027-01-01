// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.oauth;

import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;
import org.veridger.servertool.database.LedgerRefusals;

/**
 * {@code oauth-grant-revoke <family-id> | --all --reason=<text>}: revokes one active OAuth 2.1 token family or all
 * active token families immediately (local emergency recovery when the admin web is unreachable).
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class OAuthGrantRevokeCommand implements LedgerCommand {

    static final String ALL = "all";
    static final String REASON = "reason";

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<OAuthAdminService> oauth;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.OAUTH_GRANT_REVOKE;
    }

    @Override
    public Set<String> options() {
        return Set.of(ALL, REASON);
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        boolean all = CliOptions.flag(context, ALL);
        if (all) {
            if (!operands.isEmpty()) {
                throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
            }
            String reason = CliOptions.required(context, REASON);
            CliLedger target = DatabaseBeans.require(ledger);
            int revoked = target.call(() -> DatabaseBeans.require(oauth).revokeAllFamilies(reason, target.actor()));
            output.info(messages.get("oauth-grant-revoke.revoked-all", Integer.toString(revoked)));
            return;
        }
        if (CliOptions.given(context, REASON)) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        String familyId = CliOptions.onlyOperand(operands);
        CliLedger target = DatabaseBeans.require(ledger);
        target.call(LedgerRefusals.Context.OAUTH_GRANT_REVOKE,
                () -> DatabaseBeans.require(oauth).revokeTokenFamily(familyId, target.actor()));
        output.info(messages.get("oauth-grant-revoke.revoked", familyId.strip()));
    }
}
