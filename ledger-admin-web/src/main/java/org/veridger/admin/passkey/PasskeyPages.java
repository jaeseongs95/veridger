// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.passkey;

import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.veridger.domain.model.OwnerPasskey;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

/**
 * The model of the passkeys page, made from the live passkeys that the service answers: whether a registration is offered (only
 * while no passkey is live), whether the session is the enrolment session of the one-time code, the relying party and whether the
 * page is shown after a registration. This class calls no service.
 */
@Component
public class PasskeyPages {

    private final PasskeyRelyingParty party;

    public PasskeyPages(PasskeyRelyingParty party) {
        this.party = party;
    }

    Map<String, Object> model(List<OwnerPasskey> live, Authentication authentication, HttpServletRequest request) {
        return model(live, authentication, hasQueryFlag(request, "success") ? "1" : null);
    }

    Map<String, Object> model(List<OwnerPasskey> live, Authentication authentication, String success) {
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("passkeys", live);
        model.put("registrationOpen", live.isEmpty());
        model.put("enrolling", authentication.getAuthorities().stream()
                .anyMatch(granted -> Objects.equals(OwnerAccounts.ENROLL_AUTHORITY, granted.getAuthority())));
        model.put("rpId", party.rpId());
        model.put("registered", success != null);
        return model;
    }

    private static boolean hasQueryFlag(HttpServletRequest request, String name) {
        if (request.getParameterMap().containsKey(name)) {
            return true;
        }
        String qs = request.getQueryString();
        if (qs == null || qs.isEmpty()) {
            return false;
        }
        for (String part : qs.split("&")) {
            int eq = part.indexOf('=');
            if (Objects.equals(name, eq >= 0 ? part.substring(0, eq) : part)) {
                return true;
            }
        }
        return false;
    }
}
