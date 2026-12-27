// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import org.springframework.stereotype.Component;
import org.veridger.application.ci.CiTokenService;
import org.veridger.application.ci.OidcTrustService;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.workrule.WorkRuleText;

/**
 * The longest text of the inputs of the pages, read by the templates ({@code ${@inputLimits.ruleSetName()}}): each is the limit that
 * the server enforces on the same field. A browser counts UTF-16 units and the server characters, so an input never takes more than
 * the server does.
 */
@Component("inputLimits")
public class InputLimits {

    /** The label of a CI upload token. */
    public int ciTokenLabel() {
        return CiTokenService.MAX_LABEL_LENGTH;
    }

    /** The label of an OIDC trust policy. */
    public int oidcLabel() {
        return OidcTrustService.MAX_LABEL_LENGTH;
    }

    /** The name of a claim whose value an upload keeps. */
    public int oidcClaimName() {
        return OidcTrustService.MAX_CLAIM_NAME_LENGTH;
    }

    /** The name of a work rule set. */
    public int ruleSetName() {
        return WorkRuleText.MAX_SET_NAME;
    }

    /** The source quote of a work rule. */
    public int ruleSourceQuote() {
        return WorkRuleText.MAX_SOURCE_QUOTE;
    }

    /** The name of a milestone. */
    public int milestoneName() {
        return TextRule.MILESTONE_NAME.max();
    }
}
