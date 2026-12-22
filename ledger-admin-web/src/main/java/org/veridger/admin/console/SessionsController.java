// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.SessionAttribute;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.admin.session.AdminSessionCookies;
import org.veridger.application.admin.SessionScreens;
import org.veridger.application.admin.SessionScreens.PolicyForm;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Administration console page for viewing active owner sessions, configuring the absolute session timeout, revoking
 * individual sessions, and signing out all devices immediately. When a revocation or a lower timeout ends the caller's own
 * session, the response itself invalidates the server session, expires both cookies and goes to the sign-in page.
 */
@Controller
public class SessionsController {

    private static final Map<String, String> POLICY_INPUTS = Map.of("ttlValue", "ttlValue", "ttlUnit", "ttlUnit");

    private final SessionScreens screens;
    private final Pages pages;
    private final AdminSessionCookies cookies;

    public SessionsController(SessionScreens screens, Pages pages, AdminSessionCookies cookies) {
        this.screens = screens;
        this.pages = pages;
        this.cookies = cookies;
    }

    @GetMapping("/sessions")
    ModelAndView page(
            @SessionAttribute(name = AdminSessionCookies.FAMILY_ID_ATTR, required = false) String currentFamilyId) {
        return pages.page("sessions", screens.page(currentFamilyId));
    }

    @PostMapping("/sessions/policy")
    String updatePolicy(@ModelAttribute PolicyForm form,
            @SessionAttribute(name = AdminSessionCookies.FAMILY_ID_ATTR, required = false) String currentFamilyId,
            OwnerIdentity actor, HttpServletRequest request, HttpServletResponse response, RedirectAttributes flash) {
        boolean callerEnded = screens.updatePolicy(form, currentFamilyId, actor,
                pages.failure(request, "sessions", POLICY_INPUTS));
        return cookies.completePolicyUpdate(callerEnded, request, response, flash);
    }

    @PostMapping("/sessions/revoke")
    String revoke(@RequestParam(name = "familyId", required = false) String familyId,
            @SessionAttribute(name = AdminSessionCookies.FAMILY_ID_ATTR, required = false) String currentFamilyId,
            OwnerIdentity actor, HttpServletRequest request, HttpServletResponse response, RedirectAttributes flash) {
        boolean selfRevoked = screens.revokeFamily(familyId, currentFamilyId, actor,
                pages.failure(request, "sessions"));
        return cookies.completeRevoke(selfRevoked, request, response, flash);
    }

    @PostMapping("/sessions/revoke-all")
    ModelAndView revokeAll(OwnerIdentity actor, HttpServletRequest request, HttpServletResponse response) {
        screens.revokeAll(actor);
        cookies.invalidateCurrent(request, response);
        return new ModelAndView(AdminSessionCookies.SIGNED_OUT);
    }
}
