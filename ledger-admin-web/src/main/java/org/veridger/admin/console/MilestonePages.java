// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.veridger.admin.console.MilestoneWorkspaceController.Shown;
import org.veridger.application.admin.MilestoneWorkspaceScreens;
import org.veridger.application.admin.PageModel;
import org.veridger.domain.rule.HistoryEntity;

/** The addresses and the paging of the milestone pages. Calls no application service. */
@Component
public class MilestonePages {

    static final String WORKSPACE_PATH = "/milestones/workspace";

    /** The address of the test runs of a milestone. */
    static String runsHref(String project, String milestoneId) {
        return address(new Shown(project, milestoneId, HistoryEntity.TEST_RUN.token(), null, null, null, null, null, null));
    }

    /** The address of the page that {@code shown} names, to come back to it. */
    static String address(Shown shown) {
        return Links.address(WORKSPACE_PATH, pageOf(shown));
    }

    /** The parameters that name a page of a milestone, the empty ones too. */
    private static Map<String, @Nullable String> pageOf(Shown shown) {
        Map<String, @Nullable String> all = filters(shown);
        all.put("cursor", shown.cursor());
        all.put("back", shown.back());
        return all;
    }

    /** The parameters that name a page of a milestone, without the empty ones. */
    private static Map<String, String> parameters(Shown shown) {
        Map<String, String> given = new LinkedHashMap<>();
        pageOf(shown).forEach((name, value) -> {
            if (StringUtils.hasText(value)) {
                given.put(name, value);
            }
        });
        return given;
    }

    private static Map<String, @Nullable String> filters(Shown shown) {
        Map<String, @Nullable String> filters = new LinkedHashMap<>();
        filters.put("milestoneId", shown.milestoneId());
        filters.put("project", shown.project());
        filters.put("kind", shown.kind());
        filters.put("view", shown.view());
        filters.put("q", shown.q());
        filters.put("runState", shown.runState());
        filters.put("runSource", shown.runSource());
        return filters;
    }

    /** The page of a milestone with its paging and what its forms send along to come back to it. */
    PageModel workspace(Shown shown, PageModel page) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>(page.attributes());
        // a page that starts over, whatever cursor it was asked with, is the first one
        Shown current = Boolean.TRUE.equals(model.get("startsOver")) ? shown.firstPage() : shown;
        Paging paging = Paging.of(WORKSPACE_PATH, filters(current), MilestoneWorkspaceScreens.PAGE_SIZE, current.cursor(),
                current.back(), (String) model.get("next"));
        long first = (paging.number() - 1L) * paging.limit() + 1;
        model.put("shown", current);
        model.put("shownParameters", parameters(current));
        model.put("shownHref", address(current));
        model.put("paging", paging);
        model.put("firstRow", first);
        model.put("lastRow", first + rows(model) - 1);
        return PageModel.of(model);
    }

    private static int rows(Map<String, @Nullable Object> model) {
        for (String name : List.of("items", "cases", "droppedCases", "runs")) {
            if (model.get(name) instanceof List<?> rows) {
                return rows.size();
            }
        }
        return 0;
    }
}
