// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.setup;

import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The model of the driver page, made from the state that the registration service answers: the registered driver (when there is
 * one), the effective one, whether a restart is required and whether the page is shown right after a registration.
 */
final class DriverPage {

    private DriverPage() {
    }

    static Map<String, Object> model(DriverRegistrationService.State state, HttpServletRequest request) {
        return model(state, LoginPage.hasQueryFlag(request, "registered") ? "1" : null);
    }

    static Map<String, Object> model(DriverRegistrationService.State state, String registered) {
        Map<String, Object> model = new LinkedHashMap<>();
        if (state.registered() instanceof DriverRegistrationService.Registration.Present present) {
            model.put("registered", present.entry());
        }
        model.put("effective", state.effective());
        model.put("restartRequired", state.restartRequired());
        model.put("justRegistered", registered != null);
        return model;
    }
}
