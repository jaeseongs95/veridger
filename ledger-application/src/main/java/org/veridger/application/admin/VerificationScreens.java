// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.veridger.application.attachment.AttachmentPanels;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.Page;
import org.veridger.application.read.VerificationReadService;
import org.veridger.application.write.ConsoleRetractionService;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.VerificationShow;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Component;

/**
 * The verification screens of the console: the list of verification records and waived completions of every project or of
 * one, newest first, with the count of each kind; the page of one record with its check items, evidence and the records of the same
 * targets; and the retraction of a record by the owner.
 */
@Component
public class VerificationScreens {

    /**
     * The narrowing and the page of the list; blank values are absent, an absent project means every project. The period is
     * {@code all} or, by default (D-V7), the last 30 days; {@code since} is the start of that period as the first page computed
     * it, carried by the links to the next pages so that their cursors keep the filters of the first page.
     */
    public record VerificationRequest(@Nullable String project, @Nullable String show, @Nullable String targetKind,
            @Nullable String target, @Nullable String actor, int limit, @Nullable String cursor,
            @Nullable String period, @Nullable String since, boolean latestOnly) {

        /** True when the list covers every record, false for the default of the last 30 days. */
        public boolean everything() {
            return ALL.equals(period);
        }
    }

    /** The value of the period that lists every record. */
    public static final String ALL = "all";
    /** The days of the default period of the list (D-V7). */
    public static final int DEFAULT_DAYS = 30;

    /** What the owner sent to retract a record; kept so that a refusal shows the page again. */
    public record RetractForm(String id, @Nullable String reason, @Nullable String operationKey) {
    }

    /** How many records of the same targets the page of one record lists. */
    private static final int SAME_TARGET = 10;

    private final ChoiceLists choices;
    private final VerificationReadService verifications;
    private final PageSessions pageSessions;
    private final AttachmentPanels attachmentPanels;
    private final ConsoleRetractionService retractions;
    private final Clock clock;

    public VerificationScreens(ChoiceLists choices, VerificationReadService verifications, PageSessions pageSessions,
            AttachmentPanels attachmentPanels, ConsoleRetractionService retractions, Clock clock) {
        this.clock = clock;
        this.choices = choices;
        this.verifications = verifications;
        this.pageSessions = pageSessions;
        this.attachmentPanels = attachmentPanels;
        this.retractions = retractions;
    }

    /**
     * The list with the projects to choose from, the values of its filters, the counts of each kind and, for the default period,
     * its start ({@code since}).
     */
    public ListScreens.ListScreen<VerificationReadService.Row> verifications(VerificationRequest request) {
        String since = null;
        if (!request.everything()) {
            since = request.since() == null || request.since().isBlank()
                    ? clock.instant().minus(Duration.ofDays(DEFAULT_DAYS)).toString() : request.since();
        }
        VerificationReadService.ListPage listed = verifications.list(new VerificationReadService.Query(request.project(),
                request.target(), request.targetKind(), request.show(), request.actor(), since, null, request.limit(),
                request.cursor(), request.latestOnly()));
        Map<String, @Nullable Object> data = new LinkedHashMap<>();
        data.put("counts", listed);
        data.put("shows", Arrays.stream(VerificationShow.values()).map(Enum::name).toList());
        data.put("targetKinds", List.of(HistoryEntity.ISSUE.token(), HistoryEntity.SPEC.token(), HistoryEntity.TASK.token()));
        List<ProjectView> projects = ChoiceLists.orderDefaultFirst(choices.projects());
        Map<String, String> projectNames = ChoiceLists.projectNamesById(projects);
        ChoiceLists.ProjectChoice projectChoice = ChoiceLists.activeOf(projects, request.project());
        boolean projectExplicit = request.project() != null && !request.project().isBlank();
        boolean anyTestsEnabled = projects.stream().anyMatch(ProjectView::testsEnabled);
        boolean selectedTestsEnabled = projectExplicit
                ? projectChoice.selectedProject() != null && projectChoice.selectedProject().testsEnabled()
                : anyTestsEnabled;
        Optional<String> firstEnabled = projects.stream().filter(ProjectView::testsEnabled).map(ProjectView::id)
                .findFirst();
        String testsNavProject = projectExplicit ? projectChoice.selected()
                : (firstEnabled.isPresent() ? firstEnabled.orElseThrow() : projectChoice.selected());
        data.put("projectNames", projectNames);
        data.put("since", since);
        data.put("showTestTabs", selectedTestsEnabled);
        data.put("testsNavProject", testsNavProject);
        data.put("testsDisabledNotice", !selectedTestsEnabled && (projectExplicit || !projects.isEmpty()));
        Page<VerificationReadService.Row> page = new Page<>(listed.rows(), listed.truncated(), listed.nextCursor());
        return new ListScreens.ListScreen<>(projectChoice, data, page,
                pageSessions.of(listed.rows().stream().map(VerificationReadService.Row::actor)));
    }

    /**
     * The page of one record: the record, the name of its project, the files of its evidence, the records of its targets (newest
     * first) and a fresh operation key for the retraction form.
     *
     * @throws org.veridger.domain.error.LookupException NOT_FOUND when there is no such record
     */
    public PageModel verification(String id) {
        VerificationReadService.Detail detail = verifications.detail(id);
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("verificationDetail", detail);
        model.put("projectName", choices.projectName(detail.projectId()));
        model.put("attachedFiles", attachmentPanels.downloadableFilesByAttachment(detail.attachmentIds()));
        model.put("sameTarget", verifications.recentSharingTargets(detail.id(), SAME_TARGET));
        model.put("retractOperationKey", FormOperationKey.fresh());
        Stream<String> authors = Stream.concat(Stream.of(detail.performedBy()),
                detail.retraction() == null ? Stream.empty() : Stream.of(detail.retraction().retractedBy()));
        return new PageModel(model, pageSessions.of(authors));
    }

    /**
     * The owner retracts the record; a refusal shows its page again with the reason and the key the form sent (a refused write
     * does not consume it, so sending the form again is still one operation), or a fresh key when the form sent none.
     */
    public void retract(OwnerIdentity owner, RetractForm form, FailurePage<PageModel> failure) {
        failure.show(() -> {
            PageModel page = verification(form.id());
            Map<String, @Nullable Object> model = new LinkedHashMap<>(page.attributes());
            model.put("retractFailed", true);
            model.put("retractReason", form.reason());
            model.put("retractOperationKey", FormOperationKey.forForm(form.operationKey()));
            return new PageModel(model, page.sessions());
        });
        retractions.retract(owner, FormOperationKey.required(form.operationKey()), form.id(), form.reason());
    }
}
