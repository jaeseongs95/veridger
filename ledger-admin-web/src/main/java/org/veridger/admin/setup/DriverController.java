// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.setup;

import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * The driver page: what is registered, and the form that registers another (the owner only). A registration is recorded
 * with the signed-in owner. Per ADM-063, refused driver paths or class names are never echoed back to the client.
 */
@Controller
public class DriverController {

    /** The form: the jar of the driver and its {@code java.sql.Driver} class. */
    public record DriverForm(String jar, String className) {
    }

    private final DriverRegistrationService registrations;

    public DriverController(DriverRegistrationService registrations) {
        this.registrations = registrations;
    }

    @GetMapping("/driver")
    String page(@RequestParam(name = "registered", required = false) String registered, Model model) {
        model.addAllAttributes(DriverPage.model(registrations.state(), registered));
        return "driver";
    }

    @PostMapping("/driver")
    String register(@ModelAttribute DriverForm form, OwnerIdentity actor) {
        registrations.register(form.jar(), form.className(), actor);
        return "redirect:/driver?registered";
    }
}
