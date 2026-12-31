// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.oauth;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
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
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;

/**
 * {@code oauth-grant-list [--client=<client-id>]}: lists the live OAuth 2.1 token families (neither revoked nor expired),
 * of every client or of one, with the family ID that {@code oauth-grant-revoke} takes. No token is stored or printed: a
 * family is named by its ID, its session author, its client and its scopes.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class OAuthGrantListCommand implements LedgerCommand {

    private static final Set<String> OPTIONS = Set.of("client");

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<OAuthAdminService> oauth;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.OAUTH_GRANT_LIST;
    }

    @Override
    public Set<String> options() {
        return OPTIONS;
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        // CliOptions refuses an empty or blank value (MISSING_OPTION_VALUE)
        Optional<String> client = CliOptions.value(context, "client").map(String::strip);
        CliLedger target = DatabaseBeans.require(ledger);
        List<OAuthTokenFamily> live = target.call(() -> DatabaseBeans.require(oauth).listLiveFamilies()).stream()
                .filter(family -> client.isEmpty() || Objects.equals(client.orElseThrow(), family.clientId()))
                .toList();
        if (live.isEmpty()) {
            output.info(messages.get("oauth-grant-list.none"));
            return;
        }
        for (OAuthTokenFamily family : live) {
            output.info(messages.get("oauth-grant-list.line", family.familyId(), family.authorId().value(),
                    family.clientId(), family.grantedScopes(), family.createdAt().toString(),
                    family.expiresAt().toString()));
        }
    }
}
