// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.setup;

import jakarta.servlet.http.HttpServletRequest;
import org.veridger.admin.app.AdminMode;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.domain.error.AdminCode;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * The login page: the sign-in the owner chose and the one-time code of the owner's shell that reaches the registration of a
 * passkey (see {@link LoginPage}). It shows a fixed page: it reads and changes nothing of the ledger, so its handler calls no
 * service.
 */
@Controller
public class LoginController {

    private final LoginPage page;

    public LoginController(ObjectProvider<ClientRegistrationRepository> clients, LedgerAdminProperties properties,
            AdminMode mode) {
        this.page = new LoginPage(clients, properties, mode);
    }

    @GetMapping("/login")
    String page(@RequestParam(name = "error", required = false) String rawError,
            HttpServletRequest request, Model model) {
        AdminCode error = parseError(rawError);
        String logout = hasQueryFlag(request, "logout") ? "1" : null;
        model.addAllAttributes(page.model(error, logout));
        return "login";
    }

    private static AdminCode parseError(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return AdminCode.valueOf(raw.strip());
        } catch (IllegalArgumentException ignored) {
            return AdminCode.UNAUTHORIZED;
        }
    }

    static boolean hasQueryFlag(HttpServletRequest request, String name) {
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
}
