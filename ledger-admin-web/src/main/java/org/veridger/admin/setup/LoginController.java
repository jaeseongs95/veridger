// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.setup;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.ModelAndView;

/**
 * The login page: the sign-in the owner chose and the one-time code of the owner's shell that reaches the registration of a
 * passkey (see {@link LoginPage}). It shows a fixed page: it reads and changes nothing of the ledger, so its handler calls no
 * service.
 */
@Controller
@RequiredArgsConstructor
public class LoginController {

    private final LoginPage page;

    @GetMapping("/login")
    ModelAndView page(@RequestParam(name = "error", required = false) String rawError, HttpServletRequest request) {
        return new ModelAndView("login", page.model(rawError, request));
    }
}
