// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.StepUpState;
import org.veridger.application.ci.CiTokenService;
import org.veridger.application.ci.OidcTrustService;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CiToken;
import org.veridger.domain.model.OidcTrustPolicy;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;
import org.veridger.domain.value.WholeNumber;

/** The tab of the OAuth page with the upload tokens and the trust policies of all projects. */
@Component
@RequiredArgsConstructor
class CiCredentialsTab {

    /** The most upload tokens, and the most trust policies, that the list of all projects shows. */
    private static final int CI_LIST_LIMIT = 200;

    private final CiTokenService ciTokenService;
    private final OidcTrustService oidcTrustService;
    private final ChoiceLists choices;

    void put(Map<String, @Nullable Object> model) {
        // one more than the lists show, so that the page can say when a list is cut
        List<CiToken> readTokens = ciTokenService.listAll(CI_LIST_LIMIT + 1);
        List<OidcTrustPolicy> readPolicies = oidcTrustService.listAll(CI_LIST_LIMIT + 1);
        List<CiToken> ciTokens = readTokens.stream().limit(CI_LIST_LIMIT).toList();
        model.put("ciTokens", ciTokens);
        model.put("ciTokensCut", readTokens.size() > CI_LIST_LIMIT);
        model.put("ciTrustPolicies", readPolicies.stream().limit(CI_LIST_LIMIT).toList());
        model.put("ciTrustPoliciesCut", readPolicies.size() > CI_LIST_LIMIT);
        model.put("ciListLimit", CI_LIST_LIMIT);
        Set<String> ciMilestoneProjects = new LinkedHashSet<>();
        for (CiToken token : ciTokens) {
            if (token.milestoneId() != null) {
                ciMilestoneProjects.add(token.projectId());
            }
        }
        model.put("milestoneNames", ciMilestoneProjects.isEmpty() ? Map.of()
                : choices.milestoneNamesById(ciMilestoneProjects));
    }

    void revokeToken(@Nullable String tokenId, OwnerIdentity actor) {
        ciTokenService.revoke(tokenId, actor);
    }

    void setTrustState(@Nullable String policyId, @Nullable String stateText, @Nullable String versionText, OwnerIdentity actor,
            StepUpState stepUp) {
        String id = VisibleText.token(policyId);
        if (id.isEmpty()) {
            throw ValidationException.invalid("policyId", ValidationReason.REQUIRED);
        }
        OidcTrustState next = parseTrustState(stateText);
        long version = WholeNumber.required("version", versionText);
        // refuses an id that names no policy
        oidcTrustService.setState(id, next, version, actor, stepUp::requireAndConsume);
    }

    private static OidcTrustState parseTrustState(@Nullable String raw) {
        String state = VisibleText.token(raw);
        if (state.isEmpty()) {
            throw ValidationException.invalid("state", ValidationReason.REQUIRED);
        }
        return Tokens.parseName("state", state.toUpperCase(Locale.ROOT), OidcTrustState.values());
    }
}
