// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.StepUpState;

/**
 * Adds step-up re-authentication and navigation context to {@code /projects/{id}/ci} pages without calling any service.
 */
@Component
public class ProjectCiPages {

    PageModel page(String projectId, PageModel screen, StepUpState stepUp) {
        StepUpState safeStepUp = stepUp == null ? StepUpState.unverified(StepUpState.METHOD_UNKNOWN) : stepUp;
        Map<String, Object> model = new LinkedHashMap<>(screen.attributes());
        model.put("stepUpVerified", safeStepUp.verified());
        model.put("stepUpMethod", safeStepUp.signInMethod());
        model.put("returnTo", "/projects/" + projectId + "/ci");
        return new PageModel(model, screen.sessions());
    }
}
