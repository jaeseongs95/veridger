// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import org.veridger.application.ci.CiTokenService;
import org.veridger.application.ci.OidcTrustService;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.workrule.WorkRuleText;

/**
 * The longest text of the inputs of the pages, which every page reads as {@code limits} ({@link Pages}): each is the limit that the
 * server enforces on the same field. A browser counts UTF-16 units and the server characters, so an input never takes more than the
 * server does.
 *
 * @param ciTokenLabel    the label of a CI upload token
 * @param oidcLabel       the label of an OIDC trust policy
 * @param oidcClaimName   the name of a claim whose value an upload keeps
 * @param ruleSetName     the name of a work rule set
 * @param ruleSourceQuote the source quote of a work rule
 * @param milestoneName   the name of a milestone
 */
public record InputLimits(int ciTokenLabel, int oidcLabel, int oidcClaimName, int ruleSetName, int ruleSourceQuote,
        int milestoneName) {

    /** The limits of this server. */
    static final InputLimits OF_THE_SERVER = new InputLimits(CiTokenService.MAX_LABEL_LENGTH, OidcTrustService.MAX_LABEL_LENGTH,
            OidcTrustService.MAX_CLAIM_NAME_LENGTH, WorkRuleText.MAX_SET_NAME, WorkRuleText.MAX_SOURCE_QUOTE,
            TextRule.MILESTONE_NAME.max());
}
