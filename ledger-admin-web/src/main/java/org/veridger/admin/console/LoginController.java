// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.ModelAndView;
import org.veridger.admin.setup.LoginPage;
import org.veridger.application.admin.PasskeyService;

/**
 * The login page of the console: the sign-in the owner chose and the one-time code of the owner's shell that reaches the
 * registration of a passkey (see {@link LoginPage}). It changes nothing of the ledger; it reads only whether a passkey is live.
 */
@Controller
@RequiredArgsConstructor
public class LoginController {

    private final PasskeyService passkeys;
    private final LoginPage page;

    @GetMapping("/login")
    ModelAndView page(@RequestParam(name = "error", required = false) String rawError, HttpServletRequest request) {
        return new ModelAndView("login", page.model(passkeys.registered(), rawError, request));
    }
}
