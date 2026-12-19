// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.Objects;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** The home page: the MCP server, the counts per state and what needs attention. */
@Controller
public class OverviewController {

    private final OverviewService overview;
    private final Pages pages;

    public OverviewController(OverviewService overview, Pages pages) {
        this.overview = Objects.requireNonNull(overview, "overview");
        this.pages = Objects.requireNonNull(pages, "pages");
    }

    @GetMapping("/")
    String page(@RequestParam(name = "project", required = false) String project,
            @RequestParam(name = "attentionKind", required = false) String attentionKind, Model model) {
        pages.fill(model, overview.page(project, attentionKind));
        return "overview";
    }
}
