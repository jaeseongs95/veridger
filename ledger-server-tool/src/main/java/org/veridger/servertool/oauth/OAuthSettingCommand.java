// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.oauth;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.application.oauth.OAuthSettingService;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.domain.model.OAuthSetting;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;

/**
 * {@code oauth-setting [--state=<OFF|PAUSED>]}: inspects the stored {@code oauth_setting} row or narrows the OAuth
 * operational state to {@code OFF} or {@code PAUSED} locally when the admin web is unreachable.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class OAuthSettingCommand implements LedgerCommand {

    static final String STATE = "state";

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<OAuthSettingService> oauthSettings;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.OAUTH_SETTING;
    }

    @Override
    public Set<String> options() {
        return Set.of(STATE);
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String rawState = CliOptions.valueOrNull(context, STATE);
        OAuthOperationalState parsed = rawState == null ? null : parseState(rawState);
        CliLedger target = DatabaseBeans.require(ledger);
        if (parsed == null) {
            OAuthSetting current = target.call(() -> DatabaseBeans.require(oauthSettings).readStored());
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
        OAuthSetting updated = target.call(() -> DatabaseBeans.require(oauthSettings).narrowOperationalState(parsed, target.actor()));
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
