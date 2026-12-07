// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.history.Change;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.CriterionRepository;
import org.veridger.database.repository.CriterionVersionArchiveRepository;
import org.veridger.database.repository.CriterionVersionArchiveRepository.Archived;
import org.veridger.database.repository.CriterionVersionArchiveRepository.LinkHistoryRow;
import org.veridger.database.repository.CriterionVersionArchiveRepository.SourceKind;
import org.veridger.database.repository.CriterionVersionBackupRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.rule.LockOrder;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;

/**
 * The owner's restore of the 12.x links of a release criterion to a version other than its own milestone, which the upgrade to
 * milestones could not carry, into the read-only archive of such links ({@code criterion_version_link}), or the owner's record
 * that such a link is given up. The command {@code ledger-cli criterion-version-links} runs it.
 *
 * <p>The links come from one of two sources:
 * <ul>
 * <li>the history of the ledger ({@link #historyLinks}): the rows that the decision {@code keep} of the upgrade wrote
 *     ({@link Source#HISTORY_KEEP}, every link of that upgrade), and the 12.x rows that linked a criterion to a version
 *     with no later row that unlinked it ({@link Source#HISTORY}). The 12.x admin console changed such links without a
 *     history row, so the second kind can miss links: it is marked as incomplete;</li>
 * <li>a copy of the database from before the upgrade ({@link #backupLinks}, {@link Source#BACKUP}): every link, as stored.</li>
 * </ul>
 *
 * <p>Each link is matched to the milestone that its version became ({@link #plan}): the milestone of the same id and name, else
 * the milestone of the same name in the project, else the milestone of the same id (renamed since); a link of no such milestone
 * is reported as {@link Status#NO_MATCH} and never restored. A link whose milestone is the criterion's own milestone was carried
 * by the upgrade and is {@link Status#OWN_MILESTONE}.
 *
 * <p>{@link #restore} and {@link #discard} write in one transaction in the order of the locks of every owner command: the projects
 * of the links (sorted, {@link LockOrder#PROJECT}) are pinned first, the links are matched again under the pins, the archive rows
 * are inserted, and the rows of the owner's audit trail, which take the counter of its ids, are written last. A link that is in
 * the archive already, or whose discard is recorded already, is left alone, so running either again writes nothing.
 */
@Service
@Transactional
public class CriterionVersionLinkService {

    /** The field of the history changes under which a link of a criterion to a 12.x version names the version. */
    static final String VERSION_FIELD = "project_version";
    /** The field under which the upgrade decision names the id of the version. */
    static final String VERSION_ID_FIELD = "project_version_id";
    /** The field under which the upgrade decision names itself. */
    static final String DECISION_FIELD = "criterion_version_link";
    private static final String KEEP = "keep";
    private static final String LINK = "LINK";
    private static final String NONE = "none";

    /** Where a link was read: the archive keeps the same name ({@code source_kind}). */
    public enum Source {
        /** A copy of the database from before the upgrade. */
        BACKUP,
        /** A history row of the upgrade decision {@code keep}. */
        HISTORY_KEEP,
        /** A 12.x history row that linked the criterion to the version. */
        HISTORY
    }

    /** One link of a criterion to a version name of its project, with where it was read. */
    public record Link(String projectId, String criterionId, String versionId, String versionName, Source source,
            Long historyId) {
    }

    /** How the version of a link was matched to a milestone. */
    public enum Match {
        /** The milestone has the id of the version. */
        ID,
        /** The milestone has the name of the version (its id is not the id of the version, or the source has no id). */
        NAME,
        /** No milestone of the project has the id or the name of the version. */
        NONE
    }

    /** What a link is to the ledger now. */
    public enum Status {
        /** The criterion is not in the ledger. */
        NO_CRITERION,
        /** The archive holds the link. */
        RESTORED,
        /** No milestone of the project matches the version. */
        NO_MATCH,
        /** The version became the criterion's own milestone: the upgrade carried the link. */
        OWN_MILESTONE,
        /** The link can be restored into the archive. */
        RESTORABLE
    }

    /**
     * A link with its milestone ({@code null} when none matches) and its status; {@code discarded} when the owner's audit trail
     * records that it is given up.
     */
    public record Entry(Link link, String milestoneId, String milestoneName, Match match, Status status, boolean discarded) {

        /** Whether {@link #restore} writes this link. */
        public boolean restorable() {
            return status == Status.RESTORABLE;
        }

        /** Whether {@link #discard} records this link. */
        public boolean discardable() {
            return !discarded && (status == Status.RESTORABLE || status == Status.NO_MATCH || status == Status.NO_CRITERION);
        }
    }

    /** What a copy of the database answered: its schema version, whether it is from before the upgrade, and its links. */
    public record BackupLinks(int schemaVersion, boolean beforeUpgrade, List<Link> links) {
    }

    /** What a run wrote: every link with its status under the pins, and how many rows were written. */
    public record Result(List<Entry> entries, int written) {
    }

    private final CriterionVersionArchiveRepository archive;
    private final CriterionVersionBackupRepository backup;
    private final CriterionRepository criteria;
    private final MilestoneRepository milestones;
    private final ProjectPinner projectPinner;
    private final OwnerAuditWriter audit;
    private final LedgerJson json;
    private final Clock clock;

    public CriterionVersionLinkService(CriterionVersionArchiveRepository archive, CriterionVersionBackupRepository backup,
            CriterionRepository criteria, MilestoneRepository milestones, ProjectPinner projectPinner,
            OwnerAuditWriter audit, LedgerJson json, Clock clock) {
        this.archive = archive;
        this.backup = backup;
        this.criteria = criteria;
        this.milestones = milestones;
        this.projectPinner = projectPinner;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    /**
     * The links that the history of the ledger holds, of one project or of all ({@code project} null), in the order of project,
     * criterion and version name: for each criterion and version name, the last row that linked it, unless a later row
     * unlinked it. A row whose changes cannot be read, or that names no version, is not a link of this kind.
     */
    @Transactional(readOnly = true)
    public List<Link> historyLinks(String project) {
        Map<String, Link> latest = new HashMap<>();
        for (LinkHistoryRow row : archive.linkHistory(project)) {
            Map<String, Change> changes = changes(row.changes()).entries();
            Change version = changes.get(VERSION_FIELD);
            if (row.projectId() == null || version == null) {
                continue;
            }
            boolean linked = LINK.equals(row.op());
            String name = linked ? version.after() : version.before();
            if (name == null || name.isEmpty()) {
                continue;
            }
            String key = row.projectId() + '\n' + row.criterionId() + '\n' + name;
            if (!linked) {
                latest.remove(key);
                continue;
            }
            Change id = changes.get(VERSION_ID_FIELD);
            Change decision = changes.get(DECISION_FIELD);
            boolean kept = decision != null && KEEP.equals(decision.after());
            latest.put(key, new Link(row.projectId(), row.criterionId(), id == null ? null : id.after(), name,
                    kept ? Source.HISTORY_KEEP : Source.HISTORY, row.id()));
        }
        return sorted(latest.values());
    }

    /**
     * The links that a copy of the database from before the upgrade holds, of one project or of all ({@code project} null). It
     * reads the copy only, over a connection of its own; the read-only transaction of the ledger around it reads nothing.
     *
     * @param url      the JDBC URL of the copy (without a password)
     * @param account  the account that reads the copy
     * @param password its password, which the caller clears after the call
     * @param schema   the schema of the copy
     */
    @Transactional(readOnly = true)
    public BackupLinks backupLinks(String url, String account, char[] password, String schema, String project) {
        CriterionVersionBackupRepository.Read read = backup.read(
                new CriterionVersionBackupRepository.Access(url, account, password, schema), project);
        List<Link> links = read.links().stream().map(link -> new Link(link.projectId(), link.criterionId(),
                link.versionId(), link.versionName(), Source.BACKUP, null)).toList();
        return new BackupLinks(read.schemaVersion(), read.beforeUpgrade(), sorted(links));
    }

    /** Every link with its milestone and status as the ledger is now; nothing is written (the list and the dry run). */
    @Transactional(readOnly = true)
    public List<Entry> plan(List<Link> links) {
        return links.stream().map(this::entry).toList();
    }

    /**
     * Inserts every {@link Status#RESTORABLE} link into the archive with its milestone, and one {@link OwnerAction#CRIT_LINK_RESTORED}
     * row of the owner's audit trail for each; the other links are left alone.
     */
    public Result restore(List<Link> links, OwnerIdentity actor) {
        List<Entry> entries = pinAndPlan(links);
        Instant now = clock.instant();
        List<Entry> written = entries.stream().filter(Entry::restorable).toList();
        for (Entry entry : written) {
            Link link = entry.link();
            archive.insert(new Archived(link.projectId(), link.criterionId(), link.versionName(), link.versionId(),
                    entry.milestoneId(), SourceKind.valueOf(link.source().name()), link.historyId(), now, actor.value()));
        }
        written.forEach(entry -> audit.record(actor, OwnerAction.CRIT_LINK_RESTORED, subject(entry.link()), detail(entry)));
        return new Result(entries, written.size());
    }

    /**
     * Records every link that is not in the archive, not the criterion's own milestone and not given up already as given up:
     * one {@link OwnerAction#CRIT_LINK_DISCARDED} row of the owner's audit trail each. Nothing else changes.
     */
    public Result discard(List<Link> links, OwnerIdentity actor) {
        List<Entry> entries = pinAndPlan(links);
        List<Entry> written = entries.stream().filter(Entry::discardable).toList();
        written.forEach(entry -> audit.record(actor, OwnerAction.CRIT_LINK_DISCARDED, subject(entry.link()), detail(entry)));
        return new Result(entries, written.size());
    }

    /** The subject of the audit rows of a link: the criterion and the version name. */
    public static String subject(Link link) {
        return link.criterionId() + "|" + link.versionName();
    }

    private List<Entry> pinAndPlan(List<Link> links) {
        // the order of the locks: every project first, sorted as every other path pins them; the counter of the audit trail last
        links.stream().map(Link::projectId).distinct().map(ProjectId::of).sorted(LockOrder.PROJECT)
                .forEach(projectPinner::pin);
        return plan(links);
    }

    private Entry entry(Link link) {
        Optional<Criterion> found = CriterionId.parse(link.criterionId()).flatMap(criteria::findById);
        boolean discarded = archive.audited(OwnerAction.CRIT_LINK_DISCARDED, subject(link));
        if (found.isEmpty()) {
            return new Entry(link, null, null, Match.NONE, Status.NO_CRITERION, discarded);
        }
        Criterion criterion = found.orElseThrow();
        Map<String, MilestoneRepository.Entry> byId = new LinkedHashMap<>();
        Map<String, MilestoneRepository.Entry> byName = new LinkedHashMap<>();
        for (MilestoneRepository.Entry milestone : milestones.list(List.of(link.projectId()), true)) {
            byId.put(milestone.id(), milestone);
            byName.put(milestone.name(), milestone);
        }
        MilestoneRepository.Entry sameId = link.versionId() == null ? null : byId.get(link.versionId());
        MilestoneRepository.Entry sameName = byName.get(link.versionName());
        MilestoneRepository.Entry milestone;
        Match match;
        if (sameId != null && (sameName == null || Objects.equals(sameId.name(), link.versionName()))) {
            milestone = sameId;
            match = Match.ID;
        } else if (sameName != null) {
            milestone = sameName;
            match = Match.NAME;
        } else {
            return new Entry(link, null, null, Match.NONE,
                    restored(link) ? Status.RESTORED : Status.NO_MATCH, discarded);
        }
        Status status;
        if (restored(link)) {
            status = Status.RESTORED;
        } else if (Objects.equals(milestone.id(), criterion.milestoneId())) {
            // a milestone id is unique in the ledger, so the same id is the criterion's own milestone in its own project
            status = Status.OWN_MILESTONE;
        } else {
            status = Status.RESTORABLE;
        }
        return new Entry(link, milestone.id(), milestone.name(), match, status, discarded);
    }

    private boolean restored(Link link) {
        return archive.exists(link.projectId(), link.criterionId(), link.versionName());
    }

    /** The changes of a history row; a row whose changes cannot be read has none here (it names no version). */
    private ChangeSet changes(String text) {
        try {
            return json.read(text, ChangeSet.class);
        } catch (InfrastructureException unreadable) {
            return ChangeSet.empty();
        }
    }

    private static String detail(Entry entry) {
        Link link = entry.link();
        return "project=" + link.projectId() + " version_name=\"" + link.versionName() + "\" version_id="
                + orNone(link.versionId()) + " milestone_id=" + orNone(entry.milestoneId()) + " source="
                + link.source().name() + " history_id=" + (link.historyId() == null ? NONE : link.historyId());
    }

    private static String orNone(String value) {
        return value == null ? NONE : value;
    }

    private static List<Link> sorted(Collection<Link> links) {
        List<Link> out = new ArrayList<>(links);
        out.sort(Comparator.comparing(Link::projectId).thenComparing(Link::criterionId)
                .thenComparing(Link::versionName));
        return List.copyOf(out);
    }
}
