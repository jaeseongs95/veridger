// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.setup;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.ModelAndView;

/**
 * The login page of the setup mode, which has no database: it only says how to register the JDBC driver (see
 * {@link LoginPage}). The console has its own handler of the same address.
 */
@Controller
@Conditional(DriverMissingCondition.class)
@RequiredArgsConstructor
public class SetupLoginController {

    private final LoginPage page;

    @GetMapping("/login")
    ModelAndView page(@RequestParam(name = "error", required = false) String rawError, HttpServletRequest request) {
        return new ModelAndView("login", page.model(false, rawError, request));
    }
}
