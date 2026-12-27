// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.Cursors;
import org.veridger.application.read.Page;
import org.veridger.database.repository.KeysetPage;
import org.veridger.database.repository.ReviewWorkRepository;
import org.veridger.database.repository.ReviewWorkRepository.Item;
import org.veridger.domain.model.ReviewGuidelines;
import org.veridger.domain.rule.ReviewWork;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/**
 * The independent review screens of the console: the work that waits for a reviewer and the work that a reviewer returned, and the
 * guidelines that a reviewer is told to read.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class ReviewScreens {

    /** The narrowing and the page of the list; an absent project means every project, an absent kind the waiting work. */
    public record ReviewRequest(@Nullable String project, @Nullable String show, int limit, @Nullable String cursor) {
    }

    /** The guidelines as the owner sent them, with the version that was read. */
    public record GuidelinesForm(@Nullable String guidelines, long version) {
    }

    private final ChoiceLists choices;
    private final ReviewWorkRepository work;
    private final ReviewGuidelineService guidelines;
    private final PageSessions pageSessions;
    private final Cursors cursors;

    /** The items of one kind, the one that waits longest first, with the count of both kinds. */
    public ListScreens.ListScreen<Item> reviews(ReviewRequest request) {
        ReviewWork show = VisibleText.token(request.show()).isEmpty() ? ReviewWork.WAITING
                : Tokens.parse("show", request.show(), ReviewWork.values());
        String project = VisibleText.text("project", request.project(), false, true);
        Map<String, String> filter = Map.of("show", show.token(), "project", project == null ? "" : project);
        long after = cursors.decode(request.cursor(), PageCursor.Kind.REVIEWS, filter).map(Cursors.Position::number).orElse(0L);
        KeysetPage<Item> found = work.page(show, project, after, request.limit());
        String next = found.truncated() ? cursors.encode(PageCursor.Kind.REVIEWS, filter, null,
                Long.toString(found.rows().getLast().historyId())) : null;
        List<ProjectView> projects = ChoiceLists.orderDefaultFirst(choices.projects());
        Map<String, @Nullable Object> data = new LinkedHashMap<>();
        data.put("show", show.token());
        data.put("counts", Arrays.stream(ReviewWork.values())
                .collect(Collectors.toMap(ReviewWork::token, kind -> work.count(kind, project))));
        data.put("projectNames", ChoiceLists.projectNamesById(projects));
        data.put("guidelinesInEffect", guidelines.newest().filter(ReviewGuidelines::inEffect).isPresent());
        return new ListScreens.ListScreen<>(ChoiceLists.activeOf(projects, request.project()), data,
                new Page<>(found.rows(), found.truncated(), next), pageSessions.of(found.rows().stream().map(Item::author)));
    }

    /** The guidelines that are in effect, in the form that changes them. */
    public PageModel guidelines() {
        return PageModel.of(model(null));
    }

    /** Saves the guidelines; a refusal shows the page again with the text that was sent. */
    @Transactional
    public void save(GuidelinesForm form, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(model(form)));
        guidelines.save(form.guidelines(), form.version(), actor);
    }

    private Map<String, @Nullable Object> model(@Nullable GuidelinesForm sent) {
        ReviewGuidelines current = guidelines.newest().orElse(null);
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("current", current);
        model.put("form", sent != null ? sent : new GuidelinesForm(current == null ? "" : current.text(),
                current == null ? 0 : current.version()));
        model.put("maxLength", ReviewGuidelines.MAX_LENGTH);
        return model;
    }
}
