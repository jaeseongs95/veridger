// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.oauth;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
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
import org.veridger.domain.model.OAuthTokenFamily;

/**
 * {@code oauth-grant-list [--client=<client-id>]}: lists the live OAuth 2.1 token families (neither revoked nor expired),
 * of every client or of one, with the family ID that {@code oauth-grant-revoke} takes. No token is stored or printed: a
 * family is named by its ID, its session author, its client and its scopes.
 */
@Component
public class OAuthGrantListCommand implements Command {

    private static final Set<String> OPTIONS = Set.of("client");

    private final ObjectProvider<CliLedger> ledger;
    private final CliOutput output;
    private final CliMessages messages;

    OAuthGrantListCommand(ObjectProvider<CliLedger> ledger, CliOutput output, CliMessages messages) {
        this.ledger = ledger;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.OAUTH_GRANT_LIST;
    }

    @Override
    public Set<String> options() {
        return OPTIONS;
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        // CliOptions refuses an empty or blank value (MISSING_OPTION_VALUE)
        Optional<String> client = CliOptions.value(arguments, "client").map(String::strip);
        CliLedger target = DatabaseBeans.require(ledger);
        List<OAuthTokenFamily> live = target.call(() -> target.oauth().listLiveFamilies()).stream()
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
