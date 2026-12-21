// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.database.repository.AdrRepository;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.KeysetPage;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Adr;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Tokens;

/**
 * The reads of architecture decision records: the list of a project (newest number first; by default the records in force
 * or proposed, {@link AdrStatus#VALID}) and the detail of one record with its supersede chain, its links and its recent
 * history.
 */
@Service
@Transactional(readOnly = true)
public class AdrReadService {

    /** The value of the status filter that keeps the records in force and the proposed ones (the default). */
    public static final String VALID = "valid";

    /** The value of the status filter that keeps every record. */
    public static final String ALL = "all";

    /** The most records the chain of a detail follows on each side; a longer chain is cut and says so. */
    public static final int CHAIN_LIMIT = 50;

    /** The longest text of the search of the list. */
    private static final int TEXT_MAX = 300;

    /** The list of a project: the status filter (a status, {@code valid} or {@code all}), a text of the id or title. */
    public record ListQuery(@Nullable String project, @Nullable String status, @Nullable String text,
            @Nullable Number maxRows, @Nullable String cursor) {
    }

    /** One record of a list. */
    public record AdrItem(String id, String projectId, long number, String title, String status,
            @Nullable Instant decidedAt, @Nullable String supersededBy, Instant createdAt, Instant updatedAt) {
    }

    /** A linked record: its kind ({@code issue}, {@code spec}, {@code task}), id, title and state. */
    public record LinkView(String kind, String id, String title, String state) {
    }

    /**
     * A record of the supersede chain of a detail. {@code depth} is negative for a record that the record of the detail
     * replaced (directly or through others), 0 for the record of the detail, positive for its successors.
     */
    public record ChainEntry(String id, String title, String status, @Nullable Instant decidedAt, int depth) {
    }

    /**
     * The chain of a record: the records before it (that it replaced, level by level, nearest first), the record, and the
     * records after it (that replaced it, nearest first). {@code current} is the last record of the chain, the decision
     * in force (null when the last record is not accepted). {@code truncated} is true when a side was cut at
     * {@link #CHAIN_LIMIT}.
     */
    public record Chain(List<ChainEntry> entries, @Nullable String current, boolean truncated) {
    }

    /** The detail of one record. */
    public record AdrDetail(String id, String projectId, long number, String title, String status, String context,
            String decision, String alternatives, String consequences, @Nullable Instant decidedAt,
            @Nullable String supersededBy, List<String> supersedes, @Nullable String ownerActorId,
            @Nullable String originRef, long version, Instant createdAt, Instant updatedAt, String createdBy,
            List<LinkView> links, List<DetailService.MilestoneRef> milestones, Chain chain,
            List<DetailService.ChangeSummary> recentChanges) {
    }

    private final AdrRepository adrs;
    private final MilestoneRepository milestones;
    private final HistoryQueryRepository history;
    private final Cursors cursors;

    public AdrReadService(AdrRepository adrs, MilestoneRepository milestones, HistoryQueryRepository history,
            Cursors cursors) {
        this.adrs = adrs;
        this.milestones = milestones;
        this.history = history;
        this.cursors = cursors;
    }

    /** One page of the records of a project, newest number first, with the number of the records the filter holds. */
    public Page<AdrItem> list(ListQuery q) {
        if (q.project() == null || q.project().isBlank()) {
            throw ValidationException.invalid("project", ValidationReason.REQUIRED);
        }
        ProjectId project = ProjectId.of(q.project());
        String text = q.text() == null || q.text().isBlank() ? null : q.text().strip();
        if (text != null && text.codePointCount(0, text.length()) > TEXT_MAX) {
            throw ValidationException.invalid("query", ValidationReason.MUST_BE_AT_MOST_CHARS, Integer.toString(TEXT_MAX));
        }
        Set<AdrStatus> statuses = statuses(q.status());
        AdrRepository.Filter filter = new AdrRepository.Filter(project, statuses, text);
        MaxRows maxRows = cursors.maxRows(q.maxRows());
        String key = project.value() + "|" + statuses.stream().map(Enum::name).sorted().toList() + "|" + text;
        Optional<Long> before = cursors.decode(q.cursor(), PageCursor.Kind.ADRS, key).map(Cursors.Position::number);
        KeysetPage<Adr> page = before.map(no -> adrs.page(filter, no, maxRows.value()))
                .orElseGet(() -> adrs.page(filter, null, maxRows.value()));
        Page<AdrItem> result = cursors.page(page, PageCursor.Kind.ADRS, key, AdrReadService::item, _ -> null,
                adr -> Long.toString(adr.id().number()));
        long total = before.isEmpty() && !page.truncated() ? page.rows().size() : adrs.count(filter);
        return result.withMatchingCount(total);
    }

    /** The statuses of a filter value: none (every status) for {@code all}, the valid ones for null and {@code valid}. */
    static Set<AdrStatus> statuses(@Nullable String raw) {
        if (raw == null || raw.isBlank() || VALID.equals(raw.strip().toLowerCase(Locale.ROOT))) {
            return AdrStatus.VALID;
        }
        if (ALL.equals(raw.strip().toLowerCase(Locale.ROOT))) {
            return Set.of();
        }
        return Set.of(Tokens.parse("status", raw.strip().toUpperCase(Locale.ROOT), AdrStatus.values()));
    }

    /** The record of the id, or empty for a text that is no ADR id or an id that no record has. */
    public Optional<AdrDetail> find(@Nullable String rawId) {
        return AdrId.parse(rawId).flatMap(adrs::findById).map(adr -> detail(adr, null));
    }

    /**
     * The detail of a record.
     *
     * @throws LookupException NOT_FOUND when no record has the id
     */
    public AdrDetail detail(String rawId) {
        return detail(rawId, null);
    }

    /**
     * The detail of a record, refusing records outside {@code allowedProjects} with {@code NOT_FOUND}.
     */
    public AdrDetail detail(String rawId, @Nullable Set<ProjectId> allowedProjects) {
        AdrId id = AdrId.of(rawId);
        return adrs.findById(id)
                .filter(adr -> allowedProjects == null || allowedProjects.contains(adr.projectId()))
                .map(adr -> detail(adr, allowedProjects))
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of(HistoryEntity.ADR.token(), rawId)));
    }

    private AdrDetail detail(Adr adr, @Nullable Set<ProjectId> allowedProjects) {
        List<String> supersedes = adrs.supersededBy(adr.id()).stream()
                .filter(other -> allowedProjects == null || allowedProjects.contains(other.projectId()))
                .map(other -> other.id().value()).toList();
        List<LinkView> links = adrs.links(adr.id()).stream()
                .filter(link -> Objects.equals(link.projectId(), adr.projectId().value()))
                .map(link -> new LinkView(link.kind().token(), link.id(), link.title(), link.state())).toList();
        List<DetailService.MilestoneRef> refs = milestones
                .refsForItems(adr.projectId().value(), HistoryEntity.ADR, List.of(adr.id().value()))
                .getOrDefault(adr.id().value(), List.of()).stream()
                .map(ref -> new DetailService.MilestoneRef(ref.id(), ref.name())).toList();
        List<DetailService.ChangeSummary> recent = history
                .newestSummariesOfEntity(HistoryEntity.ADR, adr.id().value(), false, DetailService.RECENT_CHANGES)
                .stream().map(row -> new DetailService.ChangeSummary(row.id(), row.at(), row.authorId().value(),
                        row.op().name(), row.reason()))
                .toList();
        return new AdrDetail(adr.id().value(), adr.projectId().value(), adr.id().number(), adr.title(),
                adr.status().name(), Texts.orEmpty(adr.context()), Texts.orEmpty(adr.decision()),
                Texts.orEmpty(adr.alternatives()), Texts.orEmpty(adr.consequences()), adr.decidedAt(),
                adr.supersededByText(), supersedes, adr.ownerActorId(),
                adr.originRef(), adr.version(), adr.createdAt(), adr.updatedAt(), adr.createdBy(), links, refs,
                chain(adr, allowedProjects), recent);
    }

    /**
     * The supersede chain of a record. Forward it is a line (a record is superseded by at most one record); backward a
     * record may have replaced several, so the records before are read level by level. Each side stops at
     * {@link #CHAIN_LIMIT} records and never visits a record twice.
     */
    private Chain chain(Adr adr, @Nullable Set<ProjectId> allowedProjects) {
        Set<String> seen = new HashSet<>(List.of(adr.id().value()));
        boolean truncated = false;
        List<ChainEntry> before = new ArrayList<>();
        Deque<Adr> level = new ArrayDeque<>(List.of(adr));
        int depth = 0;
        while (!level.isEmpty()) {
            depth--;
            Deque<Adr> next = new ArrayDeque<>();
            for (Adr at : level) {
                for (Adr older : adrs.supersededBy(at.id())) {
                    if (allowedProjects != null && !allowedProjects.contains(older.projectId())) {
                        continue;
                    }
                    if (!seen.add(older.id().value())) {
                        continue;
                    }
                    if (before.size() == CHAIN_LIMIT) {
                        truncated = true;
                        break;
                    }
                    before.add(entry(older, depth));
                    next.add(older);
                }
            }
            level = truncated ? new ArrayDeque<>() : next;
        }
        List<ChainEntry> entries = new ArrayList<>(before.reversed());
        entries.add(entry(adr, 0));
        Adr last = adr;
        int ahead = 0;
        AdrId nextId;
        while ((nextId = last.supersededBy()) != null) {
            if (ahead == CHAIN_LIMIT) {
                truncated = true;
                break;
            }
            if (!seen.add(nextId.value())) {
                break;
            }
            Optional<Adr> successor = adrs.findById(nextId)
                    .filter(s -> allowedProjects == null || allowedProjects.contains(s.projectId()));
            if (successor.isEmpty()) {
                break;
            }
            last = successor.orElseThrow();
            ahead++;
            entries.add(entry(last, ahead));
        }
        String current = last.status() == AdrStatus.ACCEPTED ? last.id().value() : null;
        return new Chain(List.copyOf(entries), current, truncated);
    }

    private static ChainEntry entry(Adr adr, int depth) {
        return new ChainEntry(adr.id().value(), adr.title(), adr.status().name(), adr.decidedAt(), depth);
    }

    private static AdrItem item(Adr adr) {
        return new AdrItem(adr.id().value(), adr.projectId().value(), adr.id().number(), adr.title(),
                adr.status().name(), adr.decidedAt(), adr.supersededByText(),
                adr.createdAt(), adr.updatedAt());
    }
}
