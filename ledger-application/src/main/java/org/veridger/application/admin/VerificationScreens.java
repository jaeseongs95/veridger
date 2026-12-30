// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.attachment.AttachmentPanels;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.Page;
import org.veridger.application.read.VerificationReadService;
import org.veridger.application.write.ConsoleRetractionService;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.VerificationShow;
import org.veridger.domain.value.FilterValues;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;
import org.springframework.stereotype.Component;

/**
 * The verification screens of the console: the list of verification records and waived completions of every project or of
 * one, newest first, with the count of each kind; the page of one record with its check items, evidence and the records of the same
 * targets; and the retraction of a record by the owner.
 */
@Component
@RequiredArgsConstructor
public class VerificationScreens {

    /**
     * The narrowing and the page of the list; blank values are absent, an absent project means every project. The period is
     * {@code all} or, by default (D-V7), the last 30 days; {@code since} is the start of that period as the first page computed
     * it, carried by the links to the next pages so that their cursors keep the filters of the first page.
     */
    public record VerificationRequest(@Nullable String project, @Nullable String show, @Nullable List<String> targetKind,
            @Nullable String target, @Nullable List<String> actor, int limit, @Nullable String cursor,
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

    /** How many records of the same targets the page of one record lists, the newest ones; the list pages them. */
    private static final int SAME_TARGET = 100;

    private final ChoiceLists choices;
    private final VerificationReadService verifications;
    private final AttachmentPanels attachmentPanels;
    private final ConsoleRetractionService retractions;
    private final Clock clock;

    /**
     * The list with the projects to choose from, the values of its filters, the counts of each kind and, for the default period,
     * its start ({@code since}).
     */
    public ListScreens.ListScreen<VerificationReadService.Row> verifications(VerificationRequest request) {
        String since = null;
        if (!request.everything()) {
            since = VisibleText.token(request.since()).isEmpty()
                    ? clock.instant().minus(Duration.ofDays(DEFAULT_DAYS)).toString() : request.since();
        }
        VerificationReadService.ListPage listed = verifications.list(new VerificationReadService.Query(request.project(),
                request.target(), null, request.show(), null, since, null, request.limit(), request.cursor(),
                request.latestOnly()), new VerificationReadService.Choices(FilterValues.given(request.targetKind()),
                        FilterValues.given(request.actor())), null);
        Map<String, @Nullable Object> data = new LinkedHashMap<>();
        data.put("counts", listed);
        data.put("shows", Arrays.stream(VerificationShow.values()).map(Enum::name).toList());
        data.put("targetKinds", List.of(HistoryEntity.ISSUE.token(), HistoryEntity.SPEC.token(), HistoryEntity.TASK.token()));
        List<ProjectView> projects = ChoiceLists.orderDefaultFirst(choices.projects());
        Map<String, String> projectNames = ChoiceLists.projectNamesById(projects);
        ChoiceLists.ProjectChoice projectChoice = ChoiceLists.activeOf(projects, request.project());
        data.put("projectNames", projectNames);
        data.put("since", since);
        // the filter of who recorded offers these by name, as nobody knows the id of a session by heart
        data.put("authors", verifications.authors(request.project()));
        Page<VerificationReadService.Row> page = new Page<>(listed.rows(), listed.truncated(), listed.nextCursor())
                .withMatchingCount(total(listed, request.show()));
        return new ListScreens.ListScreen<>(projectChoice, data, page);
    }

    /** How many rows the list of this kind has: the counts hold every kind for the same filters, retracted ones apart. */
    private static long total(VerificationReadService.ListPage listed, @Nullable String show) {
        if (VisibleText.isBlank("show", show)) {
            return listed.passed() + listed.failed() + listed.retracted() + listed.waived();
        }
        return switch (Tokens.parseName("show", show, VerificationShow.values())) {
            case PASS -> listed.passed();
            case FAIL -> listed.failed();
            case RETRACTED -> listed.retracted();
            case WAIVED -> listed.waived();
        };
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
        model.put("attachedAt", attachmentPanels.uploadTimes(detail.attachmentIds()));
        List<VerificationReadService.Summary> same = verifications.recentSharingTargets(detail.id(), SAME_TARGET);
        model.put("sameTarget", same);
        model.put("sameTargetTotal", verifications.countSharingTargets(detail.id()));
        model.put("sameTargetMethods", verifications.methodSummaries(same.stream().map(VerificationReadService.Summary::id).toList()));
        model.put("retractOperationKey", FormOperationKey.fresh());
        return PageModel.of(model);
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
            return PageModel.of(model);
        });
        retractions.retract(owner, FormOperationKey.required(form.operationKey()), form.id(), form.reason());
    }
}
