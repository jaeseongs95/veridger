// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.passkey;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.veridger.admin.session.AdminSessionCookies;
import org.veridger.application.admin.PasskeyService;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.SessionAttribute;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The passkeys of the owner: the live ones (label, fingerprint, registration time), the registration of another one (the
 * ceremonies are the framework's endpoints {@code /webauthn/register/*}, driven by the script of this page; the registration is
 * open only to the enrolment session of the one-time code of the owner's shell, see {@code EnrollmentTokenService}, so the page
 * offers the registration to that session and tells any other how to get one) and the closing of one. Only one passkey may be
 * registered: while one is live the page offers no registration and says so instead ({@code registrationOpen} is false), and the
 * server refuses a registration whatever the page shows (see {@code PasskeyService}). Closing a passkey requires an
 * authenticated owner session with CSRF protection, and the last live passkey is never closed here. Closing a passkey ends every
 * session that signed in with a passkey; when the caller's session is one of them, the response itself ends the server session
 * and expires both cookies and sends the browser to the sign-in page, as a sign-out does.
 */
@Controller
public class PasskeysController {

    private final PasskeyService passkeys;
    private final PasskeyPages view;
    private final AdminSessionCookies cookies;

    public PasskeysController(PasskeyService passkeys, PasskeyPages view, AdminSessionCookies cookies) {
        this.passkeys = passkeys;
        this.view = view;
        this.cookies = cookies;
    }

    @GetMapping("/passkeys")
    String page(HttpServletRequest request, Authentication authentication, Model model) {
        String success = hasQueryFlag(request, "success") ? "1" : null;
        model.addAllAttributes(view.model(passkeys.live(), authentication, success));
        return "passkeys";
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
            if (name.equals(eq >= 0 ? part.substring(0, eq) : part)) {
                return true;
            }
        }
        return false;
    }

    @PostMapping("/passkeys/revoke")
    String revoke(@RequestParam("credentialId") String credentialId,
            @SessionAttribute(name = AdminSessionCookies.FAMILY_ID_ATTR, required = false) String currentFamilyId,
            OwnerIdentity actor, HttpServletRequest request, HttpServletResponse response, RedirectAttributes flash) {
        boolean callerClosed = passkeys.revoke(credentialId, currentFamilyId, actor);
        return cookies.completePasskeyRevoke(callerClosed, request, response, flash);
    }
}
