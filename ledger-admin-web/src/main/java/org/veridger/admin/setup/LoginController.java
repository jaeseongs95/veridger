// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.setup;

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
    String page(@RequestParam(name = "error", required = false) AdminCode error,
            @RequestParam(name = "logout", required = false) String logout, Model model) {
        model.addAllAttributes(page.model(error, logout));
        return "login";
    }
}
