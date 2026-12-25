// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriComponentsBuilder;
import org.veridger.admin.console.MilestoneWorkspaceController.Shown;
import org.veridger.application.admin.MilestoneService.Readiness;
import org.veridger.application.admin.MilestoneWorkspaceScreens;
import org.veridger.application.admin.PageModel;
import org.veridger.application.workrule.WorkRuleModels.RuleItemView;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneReadinessState;
import tools.jackson.databind.json.JsonMapper;

/** The addresses, the paging and the short texts of the milestone pages. Calls no application service. */
@Component("milestonePages")
@RequiredArgsConstructor
public class MilestonePages {

    static final String WORKSPACE_PATH = "/milestones/workspace";
    private static final String SEPARATOR = " · ";

    private final MessageSource messages;
    private final JsonMapper json;

    /** The first line of a description as plain text. */
    public String descriptionLine(String description) {
        return SafeMarkdown.plainText(description.strip().lines().findFirst().orElse(""));
    }

    /** What is left of a milestone by kind, in one line ("Issues 3 · Tasks 1") that breaks between kinds only; empty when nothing is left. */
    public String left(Readiness m) {
        return joined(count("milestones.left.issues", m.openIssues()), count("milestones.left.tasks", m.openTasks()),
                count("milestones.left.specs", m.openSpecs()), count("milestones.left.criteria", m.openCriteria()),
                count("milestones.left.tests", m.testsUnmet())).replaceAll("(?<!·) (?!·)", "\u00a0");
    }

    /** The open release criteria by how far they are; empty when every one is met. */
    public String openCriteria(Readiness m) {
        return joined(count("milestones.criteria.notMet", m.criteriaNotMet()),
                count("milestones.criteria.awaiting", m.criteriaAwaitingVerification()),
                count("milestones.criteria.notCompleted", m.criteriaRemaining()));
    }

    /** What the scripts of the page need of a milestone: to fill its edit form and to ask before it is closed or archived. */
    public String data(Readiness m) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", m.id());
        data.put("version", m.version());
        data.put("name", m.name());
        data.put("description", m.description() == null ? "" : m.description());
        data.put("status", m.status().name());
        data.put("state", m.readinessState().name());
        data.put("remaining", m.remaining());
        data.put("unverified", m.closedUnverified());
        data.put("left", left(m));
        data.put("work", joined(count("milestones.confirm.issues", m.openIssues()),
                count("milestones.confirm.tasks", m.openTasks()), count("milestones.confirm.specs", m.openSpecs())));
        data.put("criteria", joined(count("milestones.confirm.criteria", m.openCriteria())));
        data.put("tests", joined(count("milestones.confirm.tests", m.testsUnmet())));
        data.put("hidden", m.hidesCriteria() ? message("milestones.confirm.hidden",
                m.criteriaNotMet() + m.criteriaAwaitingVerification(), joined(
                        count("milestones.criteria.notMet", m.criteriaNotMet()),
                        count("milestones.criteria.awaiting", m.criteriaAwaitingVerification()))) : "");
        return json.writeValueAsString(data);
    }

    /** What the forms of the list send along, so a write comes back to the same tab. */
    public Map<String, String> listParameters(String project, String statusTab) {
        return Map.of("project", project, "tab", statusTab);
    }

    /** One hidden field of a form. */
    public record HiddenField(String name, String value) {}

    /** The hidden fields that send {@code parameters} along. */
    public List<HiddenField> hiddenFields(Map<String, String> parameters) {
        return parameters.entrySet().stream().map(entry -> new HiddenField(entry.getKey(), entry.getValue())).toList();
    }

    /** The readiness states in the order in which the question before a change names them. */
    public List<String> confirmedStates() {
        return List.of(MilestoneReadinessState.BLOCKED.name(), MilestoneReadinessState.READY_TO_CLOSE.name(),
                MilestoneReadinessState.EMPTY.name());
    }

    /** The heading of a work rule: its id, its level and its title. */
    public String ruleHeading(RuleItemView rule, String level) {
        return joined(rule.ruleId(), level, rule.title());
    }

    /** The address of the test runs of a milestone. */
    static String runsHref(String project, String milestoneId) {
        return address(new Shown(project, milestoneId, HistoryEntity.TEST_RUN.token(), null, null, null, null, null, null));
    }

    /** The address of the page that {@code shown} names, to come back to it. */
    static String address(Shown shown) {
        UriComponentsBuilder uri = UriComponentsBuilder.fromPath(WORKSPACE_PATH);
        parameters(shown).forEach(uri::queryParam);
        return uri.build().encode().toUriString().replace("+", "%2B");
    }

    /** The parameters that name a page of a milestone, without the empty ones. */
    private static Map<String, String> parameters(Shown shown) {
        Map<String, @Nullable String> all = filters(shown);
        all.put("cursor", shown.cursor());
        all.put("back", shown.back());
        Map<String, String> given = new LinkedHashMap<>();
        all.forEach((name, value) -> {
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
        return new PageModel(model, page.sessions());
    }

    private static int rows(Map<String, @Nullable Object> model) {
        for (String name : List.of("items", "cases", "droppedCases", "runs")) {
            if (model.get(name) instanceof List<?> rows) {
                return rows.size();
            }
        }
        return 0;
    }

    private @Nullable String count(String key, long count) {
        return count == 0 ? null : message(key, count);
    }

    private String message(String key, Object... args) {
        return messages.getMessage(key, args, LocaleContextHolder.getLocale());
    }

    private static String joined(@Nullable String... parts) {
        List<String> given = new ArrayList<>();
        for (String part : parts) {
            if (part != null) {
                given.add(part);
            }
        }
        return String.join(SEPARATOR, given);
    }
}
