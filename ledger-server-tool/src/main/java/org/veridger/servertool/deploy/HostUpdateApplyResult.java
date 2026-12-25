// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Outcome returned by {@link HostUpdateApplyService#apply(HostUpdateApplyOptions)}.
 *
 * @param outcome high-level execution result
 * @param statusState state token written to {@code status.properties}, or {@code null} when no status was written
 * @param targetVersion target release version ({@code MAJOR.MINOR.PATCH}), or empty when unavailable
 * @param detail sanitized human-readable detail message
 */
public record HostUpdateApplyResult(
        Outcome outcome,
        HostUpdateStatus.@Nullable State statusState,
        String targetVersion,
        String detail) {

    /** Final outcome classification of one updater invocation. */
    public enum Outcome {
        /** The update directory holds no {@code request.properties} (clean no-op exit). */
        NO_REQUEST,
        /** Another updater run holds {@code .host-update.lock} (clean no-op exit). */
        ALREADY_LOCKED,
        /** New JARs were installed, services started, health verified, and {@code SUCCEEDED} recorded. */
        SUCCEEDED,
        /** Update failed before replacing JARs (or before acquiring a safe update directory). */
        FAILED,
        /** Update failed after replacing JARs (before schema migration); previous JARs were restored and verified. */
        ROLLED_BACK,
        /** Manual recovery is required (existing marker, migration failure, or rollback recovery failure). */
        RECOVERY_REQUIRED
    }

    public HostUpdateApplyResult {
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(targetVersion, "targetVersion");
        Objects.requireNonNull(detail, "detail");
    }

    /** Whether the CLI command should exit successfully (code 0). */
    public boolean succeeded() {
        return outcome == Outcome.NO_REQUEST || outcome == Outcome.ALREADY_LOCKED || outcome == Outcome.SUCCEEDED;
    }

    static HostUpdateApplyResult noRequest() {
        return new HostUpdateApplyResult(Outcome.NO_REQUEST, null, "", "No pending update request");
    }

    static HostUpdateApplyResult alreadyLocked() {
        return new HostUpdateApplyResult(Outcome.ALREADY_LOCKED, null, "", "Another host update is already running");
    }

    static HostUpdateApplyResult succeeded(String targetVersion, String detail) {
        return new HostUpdateApplyResult(Outcome.SUCCEEDED, HostUpdateStatus.State.SUCCEEDED, targetVersion, detail);
    }

    static HostUpdateApplyResult failed(String targetVersion, String detail) {
        return new HostUpdateApplyResult(Outcome.FAILED, HostUpdateStatus.State.FAILED, targetVersion, detail);
    }

    static HostUpdateApplyResult rolledBack(String targetVersion, String detail) {
        return new HostUpdateApplyResult(Outcome.ROLLED_BACK, HostUpdateStatus.State.ROLLED_BACK, targetVersion, detail);
    }

    static HostUpdateApplyResult recoveryRequired(String targetVersion, String detail) {
        return new HostUpdateApplyResult(
                Outcome.RECOVERY_REQUIRED, HostUpdateStatus.State.RECOVERY_REQUIRED, targetVersion, detail);
    }
}
