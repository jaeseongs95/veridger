// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

/**
 * What a list of verification records asks for: passing or failing records that stand ({@code PASS}, {@code FAIL}), retracted
 * records ({@code RETRACTED}), or completions recorded with a waiver reason ({@code WAIVED}).
 */
public enum VerificationShow {
    PASS,
    FAIL,
    RETRACTED,
    WAIVED
}
