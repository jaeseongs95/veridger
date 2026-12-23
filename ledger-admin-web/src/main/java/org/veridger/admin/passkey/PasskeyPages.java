// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.passkey;

import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.veridger.admin.web.QueryFlags;
import org.veridger.domain.model.OwnerPasskey;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

/**
 * The model of the passkeys page, made from the live passkeys that the service answers: whether a registration is offered (only
 * while no passkey is live), whether the session is the enrolment session of the one-time code, the site the passkeys are bound
 * to and whether the page is shown after a registration. This class calls no service.
 */
@Component
public class PasskeyPages {

    private final PasskeyRelyingParty party;

    public PasskeyPages(PasskeyRelyingParty party) {
        this.party = party;
    }

    Map<String, Object> model(List<OwnerPasskey> live, Authentication authentication, HttpServletRequest request) {
        return model(live, authentication, QueryFlags.has(request, "success"));
    }

    Map<String, Object> model(List<OwnerPasskey> live, Authentication authentication, boolean registered) {
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("passkeys", live);
        model.put("registrationOpen", live.isEmpty());
        model.put("enrolling", authentication.getAuthorities().stream()
                .anyMatch(granted -> Objects.equals(OwnerAccounts.ENROLL_AUTHORITY, granted.getAuthority())));
        model.put("rpId", party.rpId());
        model.put("registered", registered);
        return model;
    }
}
