// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.api;

import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.application.oauth.OAuthSettingService;
import org.veridger.application.oauth.OAuthSettingService.ShownSetting;
import org.veridger.domain.model.OAuthSetting;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Tokens;

/**
 * The stored OAuth settings as JSON: what {@code oauth-setting} does. It reads them and sets the state to {@code PAUSED} or
 * {@code OFF}, never to {@code ON}. It does not depend on {@code ledger.admin.oauth.enabled}, as {@link OAuthClientsApiController}:
 * the state it stores can only take away from what the configuration of the server allows.
 */
@RestController
@RequiredArgsConstructor
public class OAuthSettingsApiController {

    /** The state to set, and the {@code shown} of the settings it was decided on. */
    public record StateChange(@Nullable String opState, @Nullable String shown) {

        @Nullable OAuthOperationalState state() {
            return opState == null ? null : Tokens.parseName("op_state", opState, OAuthOperationalState.values());
        }
    }

    /**
     * The settings as they are stored; a value that is null is the one of the configuration of the server. {@code shown} is the
     * fingerprint a change sends back.
     */
    public record SettingsView(OAuthOperationalState opState, @Nullable Boolean dcrEnabled, @Nullable Integer dcrMaxClients,
            @Nullable Integer pruneRetentionSeconds, List<String> dcrRedirectHosts, @Nullable String updatedBy,
            @Nullable Instant updatedAt, String shown) {

        static SettingsView of(ShownSetting read) {
            OAuthSetting stored = read.stored();
            Integer dcrEnabled = stored.dcrEnabledFlag();
            return new SettingsView(stored.opState(), dcrEnabled == null ? null : Boolean.valueOf(dcrEnabled == 1),
                    stored.dcrMaxClients(), stored.pruneRetentionSec(), stored.dcrRedirectHosts(), stored.updatedBy(),
                    stored.updatedAt(), read.shown());
        }
    }

    private final OAuthSettingService settings;

    @GetMapping("/api/oauth-settings")
    SettingsView read() {
        return SettingsView.of(settings.readShown());
    }

    @PatchMapping("/api/oauth-settings")
    SettingsView narrow(@RequestBody StateChange change, OwnerIdentity actor) {
        return SettingsView.of(settings.narrowOperationalState(change.state(), change.shown(), actor));
    }
}
