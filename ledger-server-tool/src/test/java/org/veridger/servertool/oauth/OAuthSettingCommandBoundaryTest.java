// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.DefaultApplicationArguments;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthSettingService;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CommandLines;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.commandline.testing.Calls;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.domain.model.OAuthSetting;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.servertool.database.CliActor;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.LedgerRefusals;
import org.veridger.servertool.database.SchemaReadiness;

/**
 * Boundary tests for {@link OAuthSettingCommand}: display formatting across default/null and populated settings
 * (including DCR flag on/off/config), invalid operands/state options, and local state narrowing.
 */
@VeridgerKind("UNIT")
class OAuthSettingCommandBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");

    private static CliLedger ledger() {
        CliActor actor = mock(CliActor.class);
        when(actor.current()).thenReturn(OwnerIdentity.of("cli:ops"));
        SchemaReadiness readiness = mock(SchemaReadiness.class);
        LedgerRefusals refusals = mock(LedgerRefusals.class);
        return new CliLedger(actor, readiness, refusals);
    }

    private static <T> ObjectProvider<T> providerOf(T bean) {
        ObjectProvider<T> provider = mock();
        when(provider.getIfAvailable()).thenReturn(bean);
        when(provider.getIfAvailable(any())).thenReturn(bean);
        return provider;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6379")
    @Test
    @DisplayName("Formats null/default and fully populated settings including DCR flag config/on/off and validates state option")
    void formatsAllSettingFieldsAndValidatesOptions() {
        CliMessages messages = mock(CliMessages.class);
        when(messages.get(any(), any(String[].class))).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            StringBuilder sb = new StringBuilder(key);
            Object[] raw = inv.getArguments();
            for (int i = 1; i < raw.length; i++) {
                if (raw[i] instanceof String[] arr) {
                    for (String s : arr) {
                        sb.append(' ').append(s);
                    }
                } else {
                    sb.append(' ').append(raw[i]);
                }
            }
            return sb.toString();
        });
        OAuthSettingService settingService = mock(OAuthSettingService.class);
        CliLedger ledger = ledger();
        RecordingOutput output = new RecordingOutput();
        OAuthSettingCommand command = new OAuthSettingCommand(providerOf(ledger), providerOf(settingService), output, messages);

        // 1. Default all-null setting
        when(settingService.readStored()).thenReturn(OAuthSetting.defaults());
        CommandLines.run(command, List.of(), new DefaultApplicationArguments(), Calls.silent());
        assertThat(output.info()).endsWith(" ON config config config loopback-only - -");

        // 2. Populated setting with dcrEnabledFlag = 1 ("on")
        RecordingOutput outOn = new RecordingOutput();
        OAuthSettingCommand cmdOn = new OAuthSettingCommand(providerOf(ledger), providerOf(settingService), outOn, messages);
        when(settingService.readStored()).thenReturn(new OAuthSetting(OAuthOperationalState.ON, 1, 25, 3600,
                List.of("app.example", "ui.example"), "passkey:owner", NOW));
        CommandLines.run(cmdOn, List.of(), new DefaultApplicationArguments(), Calls.silent());
        assertThat(outOn.info()).endsWith(" ON on 25 3600s app.example,ui.example passkey:owner " + NOW);

        // 3. Populated setting with dcrEnabledFlag = 0 ("off")
        RecordingOutput outOff = new RecordingOutput();
        OAuthSettingCommand cmdOff = new OAuthSettingCommand(providerOf(ledger), providerOf(settingService), outOff, messages);
        when(settingService.readStored()).thenReturn(new OAuthSetting(OAuthOperationalState.PAUSED, 0, 10, 900,
                List.of(), "cli:ops", NOW));
        CommandLines.run(cmdOff, List.of(), new DefaultApplicationArguments(), Calls.silent());
        assertThat(outOff.info()).endsWith(" PAUSED off 10 900s loopback-only cli:ops " + NOW);

        // 4. Local state narrowing via --state=paused
        RecordingOutput outUpdate = new RecordingOutput();
        OAuthSettingCommand cmdUpdate = new OAuthSettingCommand(providerOf(ledger), providerOf(settingService), outUpdate, messages);
        when(settingService.narrowOperationalState(OAuthOperationalState.PAUSED, OwnerIdentity.of("cli:ops")))
                .thenReturn(new OAuthSetting(OAuthOperationalState.PAUSED, null, null, null, List.of(), "cli:ops", NOW));
        CommandLines.run(cmdUpdate, List.of(), new DefaultApplicationArguments("--state=paused"), Calls.silent());
        assertThat(outUpdate.info()).contains("PAUSED");

        // 5. Rejects extra operands and unknown state values
        assertThatThrownBy(() -> CommandLines.run(command, List.of("extra"), new DefaultApplicationArguments(), Calls.silent()))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.TOO_MANY_ARGUMENTS);
        assertThatThrownBy(() -> CommandLines.run(command, List.of(), new DefaultApplicationArguments("--state=BOGUS"), Calls.silent()))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE);
    }
}
