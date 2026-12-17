// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Stamps the resolved desktop/mobile {@link ViewMode} onto each admin HTML request and emits {@code Vary} headers so
 * intermediaries never mix desktop and mobile shells.
 */
@Component
public class ViewModeInterceptor implements HandlerInterceptor {

    private final ViewModeService viewModes;

    public ViewModeInterceptor(ViewModeService viewModes) {
        this.viewModes = viewModes;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        ViewModeService.Resolution resolution = viewModes.resolve(request);
        request.setAttribute(ViewModeService.MODE_ATTR, resolution.mode());
        request.setAttribute(ViewModeService.OVERRIDDEN_ATTR, resolution.overridden());
        response.addHeader(HttpHeaders.VARY, "User-Agent, Sec-CH-UA-Mobile");
        return true;
    }
}
