// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.setup;

import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.admin.web.QueryFlags;

/**
 * The model of the driver page, made from the state that the registration service answers: the registered driver (when there is
 * one), the effective one, whether a restart is required and whether the page is shown right after a registration.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class DriverPage {

    static Map<String, Object> model(DriverRegistrationService.State state, HttpServletRequest request) {
        return model(state, QueryFlags.has(request, "registered"));
    }

    static Map<String, Object> model(DriverRegistrationService.State state, boolean registered) {
        Map<String, Object> model = new LinkedHashMap<>();
        if (state.registered() instanceof DriverRegistrationService.Registration.Present(var entry)) {
            model.put("registered", entry);
        }
        model.put("effective", state.effective());
        model.put("restartRequired", state.restartRequired());
        model.put("justRegistered", registered);
        return model;
    }
}
