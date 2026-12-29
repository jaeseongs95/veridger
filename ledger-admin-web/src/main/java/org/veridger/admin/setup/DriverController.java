// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.setup;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.veridger.admin.web.AdminHttpExceptionAdvice;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.ModelAndView;

/**
 * The driver page: what is registered, and the form that registers another (the owner only). A registration is recorded
 * with the signed-in owner. Per ADM-063, refused driver paths or class names are never echoed back to the client.
 */
@Controller
@RequiredArgsConstructor
public class DriverController {

    /** The form: the jar of the driver and its {@code java.sql.Driver} class. */
    public record DriverForm(String jar, String className) {
    }

    /** The input that is empty; a jar or a class that cannot be used is one reason for both, which the page says above the form. */
    private static final Map<String, String> INPUTS = Map.of(
            AdminHttpExceptionAdvice.refused(InfrastructureCode.DRIVER_INVALID, ErrorPhrase.DRIVER_JAR_PATH_MISSING.text()), "jar",
            AdminHttpExceptionAdvice.refused(InfrastructureCode.DRIVER_INVALID, ErrorPhrase.DRIVER_CLASS_NAME_MISSING.text()), "className");

    private final DriverRegistrationService registrations;

    @GetMapping("/driver")
    ModelAndView page(HttpServletRequest request) {
        return new ModelAndView("driver", DriverPage.model(registrations.state(), request));
    }

    @PostMapping("/driver")
    ModelAndView register(@ModelAttribute DriverForm form, OwnerIdentity actor, HttpServletRequest request) {
        registrations.register(form.jar(), form.className(), actor, state -> AdminHttpExceptionAdvice.recoverHtml(request, "driver",
                () -> DriverPage.model(state.get(), request), INPUTS));
        return new ModelAndView("redirect:/driver?registered");
    }
}
