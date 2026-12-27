// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Controller;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.admin.web.AdminHttpExceptionAdvice;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.MilestoneScreens;
import org.veridger.application.admin.MilestoneService.ReadMilestone;
import org.veridger.application.admin.MilestoneTab;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.value.OwnerIdentity;

@Controller
@RequiredArgsConstructor
public class MilestonesController {

    /** The dialog of a milestone; {@code version} is the version that the dialog was opened with, absent for a new milestone. */
    public record MilestoneForm(@Nullable String project, @Nullable String milestoneId, @Nullable Long version,
            @Nullable String name, @Nullable String description, @Nullable String tab) {}

    /** The inputs of the dialog for a milestone by the wire path of the failure. */
    static final Map<String, String> INPUTS = Map.of("milestone_name", "name", "name", "name", "milestone_description",
            "description", AdminHttpExceptionAdvice.TAKEN_VALUE, "name");

    private final MilestoneScreens screens;
    private final ChoiceLists choices;
    private final Pages pages;

    @GetMapping("/milestones")
    ModelAndView page(@RequestParam(required = false) String project, @RequestParam(required = false) String status) {
        return pages.page("milestones", screens.page(project, status));
    }

    @GetMapping("/milestones/options")
    @ResponseBody
    List<String> options(@RequestParam("project") String project) {
        return choices.milestoneNames(project);
    }

    @PostMapping("/milestones")
    String add(@ModelAttribute MilestoneForm form, HttpServletRequest request, RedirectAttributes flash) {
        screens.add(form.project(), form.name(), form.description(), form, pages.failure(request, "milestones", INPUTS));
        return saved(form.project(), MilestoneStatus.ACTIVE.name(), FlashKeys.FlashMessage.of("milestones.saved"), flash);
    }

    @PostMapping("/milestones/edit")
    String edit(@ModelAttribute MilestoneForm form, HttpServletRequest request, RedirectAttributes flash) {
        screens.update(form.project(), new ReadMilestone(form.milestoneId(), form.version()), form.name(), form.description(),
                form, form.tab(), pages.failure(request, "milestones", INPUTS));
        return saved(form.project(), MilestoneTab.orActive(form.tab()), FlashKeys.FlashMessage.of("milestones.saved"), flash);
    }

    @PostMapping("/milestones/status")
    String status(@RequestParam String project, @RequestParam String milestoneId,
            @RequestParam(required = false) Long version, @RequestParam String status,
            @RequestParam(defaultValue = "false") boolean force, @RequestParam(defaultValue = "") String tab,
            OwnerIdentity owner, HttpServletRequest request, RedirectAttributes flash) {
        var result = screens.changeStatus(project, new ReadMilestone(milestoneId, version), status, force, tab, owner,
                pages.failure(request, "milestones"));
        return saved(project, FlashKeys.milestoneTab(tab), FlashKeys.milestoneStatus(result), flash);
    }

    @PostMapping("/milestones/status/bulk")
    String bulkStatus(@RequestParam String project, @RequestParam MultiValueMap<String, String> params,
            @RequestParam String status, @RequestParam(defaultValue = "false") boolean force,
            @RequestParam(defaultValue = "") String tab, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        var result = screens.changeStatuses(project, params.get("milestoneIds"), params.get("versions"), status, force,
                tab, owner, pages.failure(request, "milestones", Map.of(),
                        Pages.keeping("chosenMilestones", FormSelections.pairs(params.get("milestoneIds"), params.get("versions")))));
        return saved(project, FlashKeys.milestoneTab(tab), FlashKeys.milestoneStatus(result), flash);
    }

    private static String saved(@Nullable String project, String statusTab, FlashKeys.FlashMessage message,
            RedirectAttributes flash) {
        flash.addAttribute("project", project);
        flash.addAttribute("status", statusTab);
        return FlashKeys.redirect(flash, message, "/milestones");
    }
}
