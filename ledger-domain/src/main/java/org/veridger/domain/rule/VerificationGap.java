// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

/**
 * Why a completion that needs a verification record is refused: there is no standing record ({@code NONE}), the latest
 * standing record failed ({@code LATEST_FAILED}), or the latest standing record is older than the reviewer's last return of
 * the work ({@code STALE_AFTER_RETURN}).
 */
public enum VerificationGap {
    NONE,
    LATEST_FAILED,
    STALE_AFTER_RETURN
}
