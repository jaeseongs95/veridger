// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.ModelAndView;

/** The home page: the MCP server, the counts per state and what needs attention. */
@Controller
@RequiredArgsConstructor
public class OverviewController {

    private final OverviewService overview;
    private final Pages pages;

    @GetMapping("/")
    ModelAndView page(@RequestParam(name = "project", required = false) String project,
            @RequestParam(name = "attentionKind", required = false) String attentionKind) {
        return pages.page("overview", overview.page(project, attentionKind));
    }
}
