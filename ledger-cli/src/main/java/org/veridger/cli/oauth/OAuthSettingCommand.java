// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.oauth;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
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
import org.veridger.domain.model.OAuthSetting;
import org.veridger.domain.rule.OAuthOperationalState;

/**
 * {@code oauth-setting [--state=<OFF|PAUSED>]}: inspects the stored {@code oauth_setting} row or narrows the OAuth
 * operational state to {@code OFF} or {@code PAUSED} locally when the admin web is unreachable.
 */
@Component
public class OAuthSettingCommand implements Command {

    static final String STATE = "state";

    private final ObjectProvider<CliLedger> ledger;
    private final CliOutput output;
    private final CliMessages messages;

    OAuthSettingCommand(ObjectProvider<CliLedger> ledger, CliOutput output, CliMessages messages) {
        this.ledger = ledger;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.OAUTH_SETTING;
    }

    @Override
    public Set<String> options() {
        return Set.of(STATE);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String rawState = CliOptions.valueOrNull(arguments, STATE);
        OAuthOperationalState parsed = rawState == null ? null : parseState(rawState);
        CliLedger target = DatabaseBeans.require(ledger);
        if (parsed == null) {
            OAuthSetting current = target.call(() -> target.oauthSettings().readStored());
            output.info(messages.get("oauth-setting.shown",
                    current.opState().name(),
                    flagText(current.dcrEnabledFlag()),
                    current.dcrMaxClients() == null ? "config" : Integer.toString(current.dcrMaxClients()),
                    current.pruneRetentionSec() == null ? "config" : current.pruneRetentionSec() + "s",
                    current.dcrRedirectHosts().isEmpty() ? "loopback-only" : String.join(",", current.dcrRedirectHosts()),
                    current.updatedBy() == null ? "-" : current.updatedBy(),
                    current.updatedAt() == null ? "-" : current.updatedAt().toString()));
            return;
        }
        OAuthSetting updated = target.call(() -> target.oauthSettings().narrowOperationalState(parsed, target.actor()));
        output.info(messages.get("oauth-setting.updated", updated.opState().name()));
    }

    private static OAuthOperationalState parseState(String raw) {
        String upper = raw.strip().toUpperCase(Locale.ROOT);
        for (OAuthOperationalState state : OAuthOperationalState.values()) {
            if (Objects.equals(state.name(), upper)) {
                return state;
            }
        }
        throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
    }

    private static String flagText(@Nullable Integer flag) {
        if (flag == null) {
            return "config";
        }
        return flag == 1 ? "on" : "off";
    }
}
