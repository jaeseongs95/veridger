// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.StepUpState;

/**
 * Adds step-up re-authentication and navigation context to {@code /projects/{id}/ci} pages without calling any service.
 */
@Component
public class ProjectCiPages {

    PageModel page(String projectId, PageModel screen, StepUpState stepUp) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>(screen.attributes());
        model.put("stepUpVerified", stepUp.verified());
        model.put("stepUpMethod", stepUp.signInMethod());
        model.put("returnTo", UriComponentsBuilder.fromPath("/projects/{id}/ci")
                .encode().buildAndExpand(projectId).toUriString());
        return new PageModel(model, screen.sessions());
    }
}
