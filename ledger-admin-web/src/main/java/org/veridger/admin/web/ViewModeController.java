// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** Switches the owner's desktop/mobile shell preference cookie and redirects back to the current admin page. */
@Controller
public class ViewModeController {

    private final ViewModeService viewModes;

    public ViewModeController(ViewModeService viewModes) {
        this.viewModes = viewModes;
    }

    @PostMapping("/ui/view-mode")
    String switchMode(@RequestParam(name = "mode", required = false) String mode,
            @RequestParam(name = "returnTo", required = false) String returnTo,
            HttpServletResponse response) {
        return viewModes.applyPreference(mode, returnTo, response);
    }
}
