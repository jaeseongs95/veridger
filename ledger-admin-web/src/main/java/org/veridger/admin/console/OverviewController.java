// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** The home page: the MCP server, the counts per state and what needs attention. */
@Controller
public class OverviewController {

    private final OverviewService overview;
    private final Pages pages;

    public OverviewController(OverviewService overview) {
        this(overview, new Pages(new SessionNames(null), new SafeMarkdown()));
    }

    @Autowired
    public OverviewController(OverviewService overview, Pages pages) {
        this.overview = overview;
        this.pages = pages;
    }

    @GetMapping("/")
    String page(@RequestParam(name = "project", required = false) String project,
            @RequestParam(name = "attentionKind", required = false) String attentionKind, Model model) {
        pages.fill(model, overview.page(project, attentionKind));
        return "overview";
    }
}
