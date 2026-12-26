// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.admin.Shown;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.OAuthSettingRepository;
import org.veridger.database.repository.OAuthSettingRepository.SettingRow;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OAuthSetting;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.DurationText;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Manages the singleton database-backed OAuth 2.1 runtime settings ({@code oauth_setting}). Server YAML settings form
 * the upper ceiling; database settings may only narrow what the server configuration permits.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class OAuthSettingService {

    public static final int DEFAULT_DCR_MAX_CLIENTS = 100;
    public static final int MAX_DCR_MAX_CLIENTS = 10_000;
    public static final Duration DEFAULT_PRUNE_RETENTION = Duration.ofDays(7);

    /** Upper-bound OAuth settings derived from {@code local.yaml}. */
    public record YamlCeiling(boolean enabled, boolean dcrEnabled, int dcrMaxClients, Duration pruneRetention) {

        public YamlCeiling(boolean enabled, boolean dcrEnabled, int dcrMaxClients, @Nullable Duration pruneRetention) {
            this.enabled = enabled;
            this.dcrEnabled = dcrEnabled;
            this.dcrMaxClients = dcrMaxClients < 1 ? DEFAULT_DCR_MAX_CLIENTS
                    : Math.min(dcrMaxClients, MAX_DCR_MAX_CLIENTS);
            this.pruneRetention = pruneRetention == null || pruneRetention.compareTo(OAuthPruneService.MIN_RETENTION) < 0
                    ? DEFAULT_PRUNE_RETENTION
                    : pruneRetention;
        }
    }

    /** Effective runtime OAuth settings computed by applying database narrowing to the YAML ceiling. */
    public record EffectiveSetting(OAuthOperationalState opState, boolean dcrEnabled, int dcrMaxClients,
            Duration pruneRetention, List<String> dcrRedirectHosts, @Nullable String updatedBy,
            @Nullable Instant updatedAt) {

        public EffectiveSetting(OAuthOperationalState opState, boolean dcrEnabled, int dcrMaxClients,
                Duration pruneRetention, @Nullable List<String> dcrRedirectHosts, @Nullable String updatedBy,
                @Nullable Instant updatedAt) {
            this.opState = Objects.requireNonNull(opState, "opState");
            this.dcrEnabled = dcrEnabled;
            this.dcrMaxClients = dcrMaxClients;
            this.pruneRetention = Objects.requireNonNull(pruneRetention, "pruneRetention");
            this.dcrRedirectHosts = dcrRedirectHosts == null ? List.of() : List.copyOf(dcrRedirectHosts);
            this.updatedBy = updatedBy;
            this.updatedAt = updatedAt;
        }
    }

    /** Owner command to update {@code oauth_setting} within the server's {@link YamlCeiling}. */
    public record UpdateSettingCommand(@Nullable OAuthOperationalState opState, @Nullable Boolean dcrEnabled,
            @Nullable Integer dcrMaxClients, @Nullable String pruneRetentionText,
            @Nullable List<@Nullable String> dcrRedirectHosts) {
    }

    /** The stored settings with their fingerprint ({@link #shown(OAuthSetting)}), for a client that sends it back with its change. */
    public record ShownSetting(OAuthSetting stored, String shown) {
    }

    private record ChangeOutcome(SettingRow before, OAuthSetting saved) {
    }

    private final OAuthSettingRepository repository;
    private final LedgerJson json;
    private final OwnerAuditWriter audit;
    private final Clock clock;

    @Transactional(readOnly = true)
    public OAuthSetting readStored() {
        return toDomain(repository.read());
    }

    @Transactional(readOnly = true)
    public ShownSetting readShown() {
        return withShown(readStored());
    }

    /** The {@link Shown} of the stored values that the settings form changes. */
    public static String shown(OAuthSetting stored) {
        return Shown.of(stored.opState(), stored.dcrEnabledFlag(), stored.dcrMaxClients(), stored.pruneRetentionSec(),
                stored.dcrRedirectHosts());
    }

    private static ShownSetting withShown(OAuthSetting stored) {
        return new ShownSetting(stored, shown(stored));
    }

    @Transactional(readOnly = true)
    public EffectiveSetting resolveEffective(YamlCeiling ceiling) {
        Objects.requireNonNull(ceiling, "ceiling");
        OAuthSetting stored = readStored();
        OAuthOperationalState effectiveOp = ceiling.enabled() ? stored.opState() : OAuthOperationalState.OFF;
        boolean effectiveDcr = ceiling.enabled() && ceiling.dcrEnabled()
                && (stored.dcrEnabledFlag() == null || stored.dcrEnabledFlag() == 1);
        int effectiveMax = stored.dcrMaxClients() == null
                ? ceiling.dcrMaxClients()
                : Math.clamp(stored.dcrMaxClients(), 1, ceiling.dcrMaxClients());
        Duration storedRetention = stored.pruneRetentionSec() == null
                ? null
                : Duration.ofSeconds(stored.pruneRetentionSec());
        Duration effectiveRetention = storedRetention == null
                ? ceiling.pruneRetention()
                : minDuration(atLeastMinimum(storedRetention), ceiling.pruneRetention());
        return new EffectiveSetting(effectiveOp, effectiveDcr, effectiveMax, effectiveRetention,
                stored.dcrRedirectHosts(), stored.updatedBy(), stored.updatedAt());
    }

    /**
     * Updates {@code oauth_setting} within {@code ceiling}, refusing any attempt to exceed what {@code local.yaml}
     * allows, and writes {@link OwnerAction#OAUTH_SETTING_SET} to {@code owner_audit}. The stored values have to be those that
     * the page showed ({@code shown}, see {@link #shown(OAuthSetting)}). {@code reauthentication} runs when the command changes a
     * setting of the dynamic registration, as the last check before the change: it spends the owner's proof, or throws when there
     * is none, and a change that is refused for what it says keeps the proof.
     */
    public OAuthSetting update(@Nullable UpdateSettingCommand command, @Nullable String shown, YamlCeiling ceiling,
            OwnerIdentity actor, Runnable reauthentication) {
        Objects.requireNonNull(ceiling, "ceiling");
        Objects.requireNonNull(actor, "actor");
        if (command == null || command.opState() == null) {
            throw ValidationException.invalid("op_state", ValidationReason.REQUIRED);
        }
        if (command.opState() == OAuthOperationalState.ON && !ceiling.enabled()) {
            throw ValidationException.invalid("op_state", ValidationReason.OAUTH_SETTING_ABOVE_CONFIG,
                    OAuthOperationalState.OFF.name());
        }
        Integer dcrEnabledFlag = null;
        if (command.dcrEnabled() != null) {
            if (Boolean.TRUE.equals(command.dcrEnabled()) && (!ceiling.enabled() || !ceiling.dcrEnabled())) {
                throw ValidationException.invalid("dcr_enabled", ValidationReason.OAUTH_SETTING_ABOVE_CONFIG, "false");
            }
            dcrEnabledFlag = Boolean.TRUE.equals(command.dcrEnabled()) ? 1 : 0;
        }
        Integer dcrMax = command.dcrMaxClients();
        if (dcrMax != null) {
            if (dcrMax < 1) {
                throw ValidationException.invalid("dcr_max_clients", ValidationReason.OUT_OF_RANGE, "1",
                        Integer.toString(ceiling.dcrMaxClients()));
            }
            if (dcrMax > ceiling.dcrMaxClients()) {
                throw ValidationException.invalid("dcr_max_clients", ValidationReason.OAUTH_SETTING_ABOVE_CONFIG,
                        Integer.toString(ceiling.dcrMaxClients()));
            }
        }
        Integer pruneSec = null;
        if (command.pruneRetentionText() != null && !command.pruneRetentionText().isBlank()) {
            Duration parsed = OAuthTokenPolicyService.parseDuration("prune_retention", command.pruneRetentionText());
            if (parsed.compareTo(OAuthPruneService.MIN_RETENTION) < 0) {
                throw ValidationException.invalid("prune_retention", ValidationReason.OUT_OF_RANGE,
                        DurationText.format(OAuthPruneService.MIN_RETENTION),
                        DurationText.format(ceiling.pruneRetention()));
            }
            if (parsed.compareTo(ceiling.pruneRetention()) > 0) {
                throw ValidationException.invalid("prune_retention", ValidationReason.OAUTH_SETTING_ABOVE_CONFIG,
                        DurationText.format(ceiling.pruneRetention()));
            }
            // local.yaml may name a longer time than the column holds
            if (parsed.toSeconds() > Integer.MAX_VALUE) {
                throw ValidationException.invalid("prune_retention", ValidationReason.OUT_OF_RANGE,
                        DurationText.format(OAuthPruneService.MIN_RETENTION), DurationText.format(Duration.ofSeconds(Integer.MAX_VALUE)));
            }
            pruneSec = Math.toIntExact(parsed.toSeconds());
        }
        List<String> validHosts = OAuthUriPolicy.requireValidDcrRedirectHosts(command.dcrRedirectHosts());
        JsonDocument hostsJson = validHosts.isEmpty() ? null : json.write(validHosts);
        Integer finalDcrEnabled = dcrEnabledFlag;
        Integer finalPruneSec = pruneSec;
        Instant now = clock.instant();

        OAuthSetting saved = audit.recordFirst(actor, OwnerAction.OAUTH_SETTING_SET, "oauth-setting", () -> {
            SettingRow before = repository.read();
            OAuthSetting stored = toDomain(before);
            Shown.require(shown, shown(stored), "oauth-setting", "1");
            if (changesDcrSettings(stored, command)) {
                reauthentication.run();
            }
            repository.update(command.opState(), finalDcrEnabled, dcrMax, finalPruneSec, hostsJson, actor.value(),
                    now);
            OAuthSetting updated = new OAuthSetting(command.opState(), finalDcrEnabled, dcrMax, finalPruneSec,
                    validHosts, actor.value(), now);
            return new ChangeOutcome(before, updated);
        }, outcome -> formatAuditDetail(outcome.before(), outcome.saved())).saved();
        OAuthOperationsLog.settingUpdated(saved.opState().name(), actor.value());
        return saved;
    }

    /**
     * Local recovery helper ({@code ledger-cli oauth-setting --state=OFF|PAUSED}): narrows the operational state to
     * {@code OFF} or {@code PAUSED} without requiring access to the MCP server's YAML file. Enabling {@code ON} via this
     * path is refused so the YAML ceiling cannot be bypassed.
     */
    public OAuthSetting narrowOperationalState(@Nullable OAuthOperationalState target, OwnerIdentity actor) {
        return narrow(target, _ -> { }, actor);
    }

    /**
     * As {@link #narrowOperationalState(OAuthOperationalState, OwnerIdentity)} for a client that read the settings before: the
     * stored values have to be those it read ({@code shown}, see {@link #readShown()}), so that a state that somebody else set
     * meanwhile is not replaced unseen.
     */
    public ShownSetting narrowOperationalState(@Nullable OAuthOperationalState target, @Nullable String shown,
            OwnerIdentity actor) {
        return withShown(narrow(target, stored -> Shown.require(shown, shown(stored), "oauth-setting", "1"), actor));
    }

    /** {@code check} gets the stored values under the lock that keeps them from changing, and refuses the change by throwing. */
    private OAuthSetting narrow(@Nullable OAuthOperationalState target, Consumer<OAuthSetting> check, OwnerIdentity actor) {
        Objects.requireNonNull(actor, "actor");
        if (target == null) {
            throw ValidationException.invalid("op_state", ValidationReason.REQUIRED);
        }
        if (target == OAuthOperationalState.ON) {
            throw ValidationException.invalid("op_state", ValidationReason.OAUTH_SETTING_ABOVE_CONFIG,
                    OAuthOperationalState.PAUSED.name());
        }
        Instant now = clock.instant();
        OAuthSetting saved = audit.recordFirst(actor, OwnerAction.OAUTH_SETTING_SET, "oauth-setting", () -> {
            SettingRow before = repository.read();
            check.accept(toDomain(before));
            repository.update(target, before.dcrEnabledFlag(), before.dcrMaxClients(), before.pruneRetentionSec(),
                    before.dcrRedirectHostsJson(), actor.value(), now);
            OAuthSetting updated = new OAuthSetting(target, before.dcrEnabledFlag(), before.dcrMaxClients(),
                    before.pruneRetentionSec(), parseHosts(before.dcrRedirectHostsJson()), actor.value(), now);
            return new ChangeOutcome(before, updated);
        }, outcome -> formatAuditDetail(outcome.before(), outcome.saved())).saved();
        OAuthOperationsLog.settingUpdated(saved.opState().name(), actor.value());
        return saved;
    }

    /** Whether {@code command} changes any DCR-specific setting relative to {@code before}. */
    public static boolean changesDcrSettings(@Nullable OAuthSetting before, @Nullable UpdateSettingCommand command) {
        if (before == null || command == null) {
            return true;
        }
        Integer nextDcrFlag = command.dcrEnabled() == null ? null : (Boolean.TRUE.equals(command.dcrEnabled()) ? 1 : 0);
        List<String> nextHosts = command.dcrRedirectHosts() == null ? List.of() : command.dcrRedirectHosts();
        return !Objects.equals(before.dcrEnabledFlag(), nextDcrFlag)
                || !Objects.equals(before.dcrMaxClients(), command.dcrMaxClients())
                || !Objects.equals(before.dcrRedirectHosts(), nextHosts);
    }

    private OAuthSetting toDomain(SettingRow row) {
        return new OAuthSetting(
                row.opState(),
                row.dcrEnabledFlag(),
                row.dcrMaxClients(),
                row.pruneRetentionSec(),
                parseHosts(row.dcrRedirectHostsJson()),
                row.updatedBy(),
                row.updatedAt());
    }

    private List<String> parseHosts(@Nullable JsonDocument hostsJson) {
        return hostsJson == null ? List.of() : List.of(json.read(hostsJson, String[].class));
    }

    private static String formatAuditDetail(SettingRow before, OAuthSetting after) {
        return "op_state=" + before.opState().name() + "->" + after.opState().name()
                + " dcr_enabled=" + flagText(after.dcrEnabledFlag())
                + " dcr_max=" + (after.dcrMaxClients() == null ? "config" : after.dcrMaxClients())
                + " prune_sec=" + (after.pruneRetentionSec() == null ? "config" : after.pruneRetentionSec())
                + " dcr_hosts=" + after.dcrRedirectHosts().size();
    }

    private static String flagText(@Nullable Integer flag) {
        if (flag == null) {
            return "config";
        }
        return flag == 1 ? "on" : "off";
    }

    private static Duration minDuration(Duration a, Duration b) {
        return a.compareTo(b) <= 0 ? a : b;
    }

    private static Duration atLeastMinimum(Duration retention) {
        return retention.compareTo(OAuthPruneService.MIN_RETENTION) >= 0 ? retention : OAuthPruneService.MIN_RETENTION;
    }
}
