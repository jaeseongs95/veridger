// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.SessionAttribute;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.admin.session.AdminSessionCookies;
import org.veridger.application.admin.SessionScreens;
import org.veridger.application.admin.SessionScreens.PolicyForm;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Administration console page for viewing active owner sessions, configuring the absolute session timeout, revoking
 * individual sessions, and signing out all devices immediately.
 */
@Controller
public class SessionsController {

    private static final Map<String, String> POLICY_INPUTS = Map.of("ttlValue", "ttlValue", "ttlUnit", "ttlUnit");

    private final SessionScreens screens;
    private final Pages pages;

    public SessionsController(SessionScreens screens, Pages pages) {
        this.screens = screens;
        this.pages = pages;
    }

    @GetMapping("/sessions")
    String page(@SessionAttribute(name = AdminSessionCookies.FAMILY_ID_ATTR, required = false) String currentFamilyId,
            Model model) {
        pages.fill(model, screens.page(currentFamilyId));
        return "sessions";
    }

    @PostMapping("/sessions/policy")
    String updatePolicy(@ModelAttribute PolicyForm form,
            @SessionAttribute(name = AdminSessionCookies.FAMILY_ID_ATTR, required = false) String currentFamilyId,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        screens.updatePolicy(form, currentFamilyId, actor, pages.failure(request, "sessions", POLICY_INPUTS));
        flash.addFlashAttribute("flashKey", "flash.sessionPolicyUpdated");
        return "redirect:/sessions";
    }

    @PostMapping("/sessions/revoke")
    String revoke(@RequestParam(name = "familyId", required = false) String familyId,
            @SessionAttribute(name = AdminSessionCookies.FAMILY_ID_ATTR, required = false) String currentFamilyId,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        screens.revokeFamily(familyId, currentFamilyId, actor, pages.failure(request, "sessions"));
        flash.addFlashAttribute("flashKey", "flash.sessionRevoked");
        return "redirect:/sessions";
    }

    @PostMapping("/sessions/revoke-all")
    String revokeAll(OwnerIdentity actor) {
        screens.revokeAll(actor);
        return "redirect:/login?logout";
    }
}
