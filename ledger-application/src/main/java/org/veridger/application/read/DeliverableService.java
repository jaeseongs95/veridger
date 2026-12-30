// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.read.DetailService.DeliverableView;
import org.veridger.application.tests.RecordEvidence;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.DeliverableQueryRepository;
import org.veridger.database.repository.DeliverableQueryRepository.CheckFilter;
import org.veridger.database.repository.DeliverableQueryRepository.Filter;
import org.veridger.database.repository.DeliverableQueryRepository.Row;
import org.veridger.database.repository.KeysetPage;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.FilterValues;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The deliverables of every project, as the console lists and shows them: filtered by project (and its milestone), the kind of the
 * target and the target id, the kind of the deliverable, the result of its check and whether it has an attachment, newest first,
 * in keyset pages. No attachment file is read. Every filter is a closed set or a checked text: an unknown value is a validation
 * failure that names the allowed values.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class DeliverableService {

    /** The longest target id (the column of the deliverable). */
    public static final int MAX_TARGET_ID = 120;

    /** The longest text the summaries are searched for. */
    public static final int MAX_SEARCH = 200;

    /** The filter value of a deliverable that has no check result. */
    public static final String NO_CHECK = "none";

    /** The filter values of a deliverable with or without an attachment. */
    public static final String WITH_ATTACHMENT = "yes";
    public static final String WITHOUT_ATTACHMENT = "no";

    /** The digits of a deliverable id: at most 18, so that every one fits a {@code long}. */
    private static final Pattern NUMBER = Pattern.compile("[0-9]{1,18}");

    /**
     * The filters and the page of the list, as the query string carries them; a blank text is a filter that is not given.
     *
     * @param target the token of the kind of target ({@code issue}, {@code spec}, {@code task})
     * @param check a token of a check result, or {@value #NO_CHECK}
     * @param attachment {@value #WITH_ATTACHMENT} or {@value #WITHOUT_ATTACHMENT}
     */
    public record DeliverablesQuery(@Nullable String project, @Nullable String milestone, @Nullable String target,
            @Nullable String kind, @Nullable String check, @Nullable String attachment, @Nullable String targetId,
            @Nullable Number maxRows, @Nullable String cursor) {

        public DeliverablesQuery {
            project = Texts.nullIfBlank(project);
            milestone = Texts.nullIfBlank(milestone);
            target = Texts.nullIfBlank(target);
            kind = Texts.nullIfBlank(kind);
            check = Texts.nullIfBlank(check);
            attachment = Texts.nullIfBlank(attachment);
            targetId = Texts.nullIfBlank(targetId);
            cursor = Texts.nullIfBlank(cursor);
        }
    }

    /**
     * The values of the filters that a screen lets the reader choose several of, in the place of the one value that a
     * {@link DeliverablesQuery} takes. A list without them is not narrowed by that filter.
     */
    public record Choices(@Nullable List<String> target, @Nullable List<String> kind, @Nullable List<String> check) {

        public Choices {
            target = FilterValues.given(target);
            kind = FilterValues.given(kind);
            check = FilterValues.given(check);
        }

        private static Choices of(DeliverablesQuery q) {
            return new Choices(FilterValues.one(q.target()), FilterValues.one(q.kind()), FilterValues.one(q.check()));
        }
    }

    /**
     * One deliverable as the list shows it: its target (the token of the kind, the id, the project and the title, the last two
     * absent when the target does not exist), its kind, summary, the token of its check result and its attachment id (each may be
     * absent), and who recorded it when.
     */
    public record DeliverableItem(long id, String target, String targetId, @Nullable String projectId,
            @Nullable String targetTitle, String kind, @Nullable String summary, @Nullable String checkResult,
            @Nullable String attachmentId, String by, Instant at) {
    }

    /** One deliverable with its target, as its page shows it. */
    public record DeliverableDetail(String target, String targetId, @Nullable String projectId,
            @Nullable String targetTitle, DeliverableView deliverable, List<RecordEvidence.EvidenceRun> evidenceRuns) {
    }

    private final DeliverableQueryRepository queries;
    private final MilestoneRepository milestones;
    private final CommonCodeRepository codes;
    private final Cursors cursors;
    private final RecordEvidence evidence;

    /**
     * A page of the deliverables that match, newest first, with the number that match. Only the date range of {@code dates} is
     * used (on the time of recording); the order is always the order of recording, newest first.
     *
     * @throws ValidationException for an unknown target, check or attachment value, a kind that is not a code of the deliverable
     *     kinds, a target id longer than {@value #MAX_TARGET_ID}, a milestone without a project, or a cursor of another list or
     *     other filters (the milestone is one of them)
     */
    public Page<DeliverableItem> deliverables(DeliverablesQuery q, DateRange dates) {
        return matching(q, Choices.of(q), dates, null);
    }

    /**
     * As {@link #deliverables}, only those whose summary contains {@code text}; a blank text finds every one.
     *
     * @throws ValidationException as {@link #deliverables}, and for a text longer than {@value #MAX_SEARCH} characters
     */
    public Page<DeliverableItem> search(DeliverablesQuery q, DateRange dates, @Nullable String text) {
        return search(q, Choices.of(q), dates, text);
    }

    /** As {@link #search}, narrowed by any of the chosen values in the place of the single ones of {@code q}. */
    public Page<DeliverableItem> search(DeliverablesQuery q, Choices chosen, DateRange dates, @Nullable String text) {
        return matching(q, chosen, dates, VisibleText.text("q", text, false, true, MAX_SEARCH));
    }

    /** The first {@code limit} deliverables that name the attachment, oldest first. */
    public List<DeliverableItem> ofAttachment(String attachmentId, int limit) {
        return queries.ofAttachment(attachmentId, limit).stream().map(DeliverableService::item).toList();
    }

    private Page<DeliverableItem> matching(DeliverablesQuery q, Choices chosen, DateRange dates, @Nullable String text) {
        String milestone = TextRule.MILESTONE_NAME.optional(q.milestone());
        ProjectId project = q.project() == null ? null : ProjectId.of(q.project());
        if (milestone != null && project == null) {
            throw ValidationException.invalid("project", ValidationReason.REQUIRED_WHEN_SET, "milestone");
        }
        Filter named = new Filter(project, null, FilterValues.parsed(chosen.target(), DeliverableService::target),
                FilterValues.parsed(chosen.kind(), this::kind), FilterValues.parsed(chosen.check(), DeliverableService::check),
                attached(q.attachment()), targetId(q.targetId()), dates.from(), dates.until());
        MaxRows maxRows = cursors.maxRows(q.maxRows());
        Object criteria = text == null ? List.of(named, Objects.toString(milestone, ""))
                : List.of(named, Objects.toString(milestone, ""), text);
        Optional<Long> after = cursors.decode(q.cursor(), PageCursor.Kind.DELIVERABLES, criteria)
                .map(Cursors.Position::number);
        Filter filter = named;
        if (milestone != null) {
            var found = milestones.find(project.value(), milestone);
            if (found.isEmpty()) {
                return new Page<>(List.of(), false, null, 0L);
            }
            filter = new Filter(project, found.orElseThrow().id(), named.targets(), named.kinds(), named.checks(),
                    named.attached(), named.targetId(), named.from(), named.until());
        }
        Filter matching = filter;
        Long position = after.orElse(null);
        KeysetPage<Row> rows = text == null ? queries.page(matching, maxRows, position)
                : queries.search(matching, text, maxRows, position);
        long count;
        if (after.isEmpty() && !rows.truncated()) {
            count = rows.rows().size();
        } else {
            count = text == null ? queries.count(matching) : queries.countFound(matching, text);
        }
        Page<DeliverableItem> page = cursors.page(rows, PageCursor.Kind.DELIVERABLES, criteria, DeliverableService::item,
                _ -> null, row -> Long.toString(row.id()));
        return page.withMatchingCount(count);
    }

    /**
     * One deliverable by its id (the text of a page address).
     *
     * @throws ValidationException NOT_AN_INTEGER when the text is not a number of at most 18 digits
     * @throws LookupException NOT_FOUND when no deliverable has the id
     */
    public DeliverableDetail deliverable(@Nullable String id) {
        if (id == null || !NUMBER.matcher(id).matches()) {
            throw ValidationException.invalid("id", ValidationReason.NOT_AN_INTEGER);
        }
        Row row = queries.find(Long.parseLong(id))
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("deliverable", id)));
        DeliverableView view = new DeliverableView(row.id(), row.kind().value(), row.deliverableRef(), row.location(),
                row.summary(), row.checkRef(), token(row.checkResult()), row.checkedAt(), row.attachmentId(),
                row.recordedBy(), row.recordedAt());
        List<RecordEvidence.EvidenceRun> runs = row.projectId() == null || !"code_change".equals(view.kind()) ? List.of()
                : evidence.runsOfCommit(row.projectId(), row.target().historyEntity(), row.targetId(), view.deliverableRef());
        return new DeliverableDetail(row.target().token(), row.targetId(), row.projectId(), row.targetTitle(), view, runs);
    }

    private static DeliverableItem item(Row row) {
        return new DeliverableItem(row.id(), row.target().token(), row.targetId(), row.projectId(), row.targetTitle(),
                row.kind().value(), row.summary(), token(row.checkResult()), row.attachmentId(), row.recordedBy(),
                row.recordedAt());
    }

    private static @Nullable String token(@Nullable CheckResult result) {
        return result == null ? null : result.token();
    }

    private static DeliverableTarget target(String raw) {
        return Tokens.parse("target", raw, DeliverableTarget.values());
    }

    /**
     * The deliverable kind of the filter: a code of {@code DELIVERABLE_KIND}, a retired one too (old rows keep it). A text that is
     * no code is MUST_MATCH; a code that the group does not hold is UNKNOWN_VALUE naming the codes of the group.
     */
    private CodeValue kind(String raw) {
        if (!CodeValue.FORMAT.matcher(raw).matches()) {
            throw ValidationException.invalid("kind", ValidationReason.MUST_MATCH, CodeValue.FORMAT.pattern());
        }
        CodeValue kind = CodeValue.of(raw);
        List<CodeValue> known = codes.catalog(CodeGroup.DELIVERABLE_KIND).entries().stream().map(CommonCode::code).toList();
        if (!known.contains(kind)) {
            throw ValidationException.invalid("kind", ValidationReason.UNKNOWN_VALUE,
                    known.stream().map(CodeValue::value).sorted().toList(), raw);
        }
        return kind;
    }

    private static CheckFilter check(String raw) {
        if (Objects.equals(NO_CHECK, raw)) {
            return CheckFilter.NONE;
        }
        return CheckFilter.valueOf(Tokens.find(raw, CheckResult.values()).orElseThrow(() -> ValidationException.invalid(
                "check", ValidationReason.UNKNOWN_VALUE, checkValues(), raw)).name());
    }

    /** The values of the check filter: the tokens of the results, then {@value #NO_CHECK}. */
    public static List<String> checkValues() {
        return Stream.concat(Tokens.allowed(CheckResult.values()).stream(), Stream.of(NO_CHECK)).toList();
    }

    private static @Nullable Boolean attached(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        if (Objects.equals(WITH_ATTACHMENT, raw)) {
            return Boolean.TRUE;
        }
        if (Objects.equals(WITHOUT_ATTACHMENT, raw)) {
            return Boolean.FALSE;
        }
        throw ValidationException.invalid("attachment", ValidationReason.UNKNOWN_VALUE,
                List.of(WITH_ATTACHMENT, WITHOUT_ATTACHMENT), raw);
    }

    private static @Nullable String targetId(@Nullable String raw) {
        if (raw != null && raw.length() > MAX_TARGET_ID) {
            throw ValidationException.invalid("targetId", ValidationReason.MUST_BE_AT_MOST_CHARS,
                    Integer.toString(MAX_TARGET_ID));
        }
        return raw;
    }
}
