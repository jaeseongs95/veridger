// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.rule.OwnerAction;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes the milestones of the history rows that were there before {@code V62__history_milestones.sql} made the table for them. The
 * rows are read again in the order they were written: a row that creates a record in a milestone or links it starts the link, a row
 * that unlinks it ends it, and every row of the record in between is of the milestone. A row of a link, a case or a deliverable is
 * of the milestones of the records it names, and a row of a verification of those of its targets; a row of a test run, a test
 * scope, a waiver or a milestone is of that one milestone.
 *
 * <p>The rows name a milestone by its name, so its renames are followed too: a name means the milestone that had it then. Nothing
 * is guessed. A name that no milestone, or more than one, had at that time names none. A link that the history starts but whose end it
 * does not tell (it is started twice, or it is gone now without an unlink) is known only for the rows that name it, and so is a
 * link whose start the history does not tell.
 */
@Repository
public class HistoryMilestoneFillRepository {

    private static final String AFTER_FILE = "V62__history_milestones.sql";
    private static final String MILESTONE = "milestone";
    private static final String MILESTONE_ID = "milestone_id";

    /** The detail of the owner's audit row of a rename that wrote no history row: these three, each with its value behind it. */
    private static final String RENAMED_ID = "milestone_id=";
    private static final String RENAMED_FROM = " old_name=\"";
    private static final String RENAMED_TO = "\" new_name=\"";

    /** The kinds of rows that can be of a milestone; the others (work rules) are of none. */
    private static final List<String> KINDS = List.of(HistoryEntity.ISSUE.name(), HistoryEntity.SPEC.name(),
            HistoryEntity.TASK.name(), HistoryEntity.CRITERION.name(), HistoryEntity.ADR.name(), HistoryEntity.ISSUE_CASE.name(),
            HistoryEntity.ISSUE_TASK.name(), HistoryEntity.ISSUE_SPEC.name(), HistoryEntity.ISSUE_RELATION.name(),
            HistoryEntity.ISSUE_RULE_LINK.name(), HistoryEntity.SPEC_TASK.name(), HistoryEntity.CRITERION_LINK.name(),
            HistoryEntity.ADR_LINK.name(), HistoryEntity.DELIVERABLE.name(), HistoryEntity.MILESTONE.name(),
            HistoryEntity.TEST_CASE.name(), HistoryEntity.TEST_PLAN.name(), HistoryEntity.TEST_RUN.name(),
            HistoryEntity.TEST_SCOPE.name(), HistoryEntity.VERIFICATION.name());

    /** A record that has milestones of its own, in the project of its row. */
    private record Item(String project, HistoryEntity kind, String id) {
    }

    /** What a row changed in one field; a value is null when the field was empty. */
    private record Change(@Nullable String before, @Nullable String after) {
        private static final Change NONE = new Change(null, null);
    }

    /** A history row; {@code operation} is the id of the first row that its operation wrote. */
    private record Row(long id, Instant at, long operation, HistoryEntity entity, String entityId, @Nullable String ownerKey,
            String project, @Nullable Long correctsId, Map<String, Change> changes) {

        Change change(String field) {
            return changes.getOrDefault(field, Change.NONE);
        }
    }

    /** The time from the history row {@code from} to {@code to}, both included, in which a record was linked to the milestone. */
    private record Span(String milestoneId, long from, long to) {
    }

    /** A test case that is linked now, and since when. */
    private record CaseLink(String milestoneId, Instant since) {
    }

    private record Rename(String milestoneId, Instant at, String before, String after) {
    }

    private record Milestone(String id, String project, String name) {
    }

    private final JdbcClient jdbc;
    private final HistoryMilestoneRepository milestones;
    private final JsonMapper json;

    public HistoryMilestoneFillRepository(JdbcClient jdbc, HistoryMilestoneRepository milestones, JsonMapper json) {
        this.jdbc = StateParameters.binding(jdbc);
        this.milestones = milestones;
        this.json = json;
    }

    /** Writes the milestones of the rows when {@code fileName} is the schema file that made their table; nothing for any other. */
    public void fillAfter(String fileName) {
        if (AFTER_FILE.equals(fileName)) {
            fill();
        }
    }

    private void fill() {
        List<Row> rows = rows();
        if (rows.isEmpty()) {
            return;
        }
        Map<Item, List<CaseLink>> cases = casesLinkedNow();
        Ledger ledger = new Ledger(allMilestones(), auditedRenames(), rows, linksNow(cases), caseNumbers());
        Map<Item, List<Span>> spans = new Links(ledger).read(rows);
        Map<String, String> runs = milestonesById("SELECT id, milestone_id FROM test_run");
        Map<String, String> waivers = milestonesById("SELECT id, milestone_id FROM test_case_waiver");
        Map<String, List<VerificationRepository.Target>> verified = verificationTargets();
        Map<Long, Row> byId = new HashMap<>();
        rows.forEach(row -> byId.put(row.id(), row));
        List<HistoryMilestoneRepository.Row> out = new ArrayList<>();
        Names names = ledger.names();
        // the milestone that the creation of each earlier test plan named: its later rows name none
        Map<Item, Set<String>> plans = new HashMap<>();
        for (Row row : rows) {
            names.advanceTo(row);
            Set<String> found = new TreeSet<>(named(row, names, ledger));
            if (row.entity() == HistoryEntity.TEST_PLAN) {
                found.addAll(plans.computeIfAbsent(new Item(row.project(), row.entity(), row.entityId()), _ -> Set.copyOf(found)));
            }
            String single = singleMilestone(row, ledger, runs, waivers);
            if (single != null) {
                found.add(single);
            } else {
                for (Item item : items(row, byId, verified)) {
                    Item now = ledger.numbered(item);
                    spans.getOrDefault(now, List.of()).stream()
                            .filter(span -> span.from() <= row.id() && row.id() <= span.to())
                            .forEach(span -> found.add(span.milestoneId()));
                    cases.getOrDefault(now, List.of()).stream()
                            .filter(link -> !row.at().isBefore(link.since())).forEach(link -> found.add(link.milestoneId()));
                }
            }
            for (String id : found) {
                String name = names.nameOf(id);
                if (name != null) {
                    out.add(new HistoryMilestoneRepository.Row(row.id(), id, row.project(), name, row.at()));
                }
            }
        }
        milestones.insert(out);
    }

    /** The one milestone of a row of a milestone, a run, a plan, or a link or waiver of a test case; null for any other row. */
    private static @Nullable String singleMilestone(Row row, Ledger ledger, Map<String, String> runs,
            Map<String, String> waivers) {
        String id = switch (row.entity()) {
            case MILESTONE, TEST_PLAN -> row.entityId();
            case TEST_RUN -> runs.get(row.entityId());
            case TEST_CASE -> row.ownerKey() == null ? null : waivers.getOrDefault(row.ownerKey(), row.ownerKey());
            default -> null;
        };
        return id != null && ledger.isOf(id, row.project()) ? id : null;
    }

    /** The milestones that the changes of the row name. */
    private static Set<String> named(Row row, Names names, Ledger ledger) {
        Set<String> found = new HashSet<>();
        String before = resolve(row, names, ledger, true);
        String after = resolve(row, names, ledger, false);
        if (before != null) {
            found.add(before);
        }
        if (after != null) {
            found.add(after);
        }
        return found;
    }

    /** The milestone on one side of the change that the row recorded: by its id when the row has it, else by its name. */
    private static @Nullable String resolve(Row row, Names names, Ledger ledger, boolean before) {
        if (row.entity() == HistoryEntity.MILESTONE) {
            return null;
        }
        Change byId = row.change(MILESTONE_ID);
        String id = before ? byId.before() : byId.after();
        if (id != null) {
            return ledger.isOf(id, row.project()) ? id : null;
        }
        Change byName = row.change(MILESTONE);
        String name = before ? byName.before() : byName.after();
        return name == null ? null : names.idOf(row.project(), name);
    }

    /** The records that the row is about: the record itself, or the ones that a link, a case, a deliverable or a verification names. */
    private static List<Item> items(Row row, Map<Long, Row> byId, Map<String, List<VerificationRepository.Target>> verified) {
        String key = row.entityId();
        String owner = row.ownerKey();
        String project = row.project();
        return switch (row.entity()) {
            case ISSUE, SPEC, TASK, CRITERION, ADR -> List.of(new Item(project, row.entity(), key));
            case TEST_CASE -> owner == null || Objects.equals(owner, key) ? List.of(new Item(project, HistoryEntity.TEST_CASE, key))
                    : List.of(new Item(project, HistoryEntity.TEST_CASE, key), new Item(project, HistoryEntity.SPEC, owner));
            case ISSUE_CASE, ISSUE_RULE_LINK -> owner == null ? List.of() : List.of(new Item(project, HistoryEntity.ISSUE, owner));
            case DELIVERABLE -> owner == null ? List.of() : List.of(new Item(project, deliverableTarget(key), owner));
            case ISSUE_TASK -> ends(row, HistoryEntity.ISSUE, HistoryEntity.TASK);
            case ISSUE_SPEC -> ends(row, HistoryEntity.ISSUE, HistoryEntity.SPEC);
            case ISSUE_RELATION -> ends(row, HistoryEntity.ISSUE, HistoryEntity.ISSUE);
            case SPEC_TASK -> ends(row, HistoryEntity.SPEC, HistoryEntity.TASK);
            case CRITERION_LINK -> ends(row, HistoryEntity.CRITERION, criterionEnd(row, byId));
            case ADR_LINK -> ends(row, HistoryEntity.ADR, null);
            case VERIFICATION -> verified.getOrDefault(key, List.of()).stream()
                    .map(target -> new Item(project, target.entity().historyEntity(), target.id())).toList();
            default -> List.of();
        };
    }

    private static HistoryEntity deliverableTarget(String key) {
        for (DeliverableTarget target : DeliverableTarget.values()) {
            if (key.startsWith(target.token() + ":")) {
                return target.historyEntity();
            }
        }
        // the key of an older ledger, whose only target was an issue, has no prefix
        return HistoryEntity.ISSUE;
    }

    /** The two ends of a link: its owner, and the record after it in the key when its kind is known. */
    private static List<Item> ends(Row row, HistoryEntity ownerKind, @Nullable HistoryEntity otherKind) {
        String owner = row.ownerKey();
        if (owner == null) {
            return List.of();
        }
        List<Item> found = new ArrayList<>();
        found.add(new Item(row.project(), ownerKind, owner));
        if (row.entityId().startsWith(owner + "|")) {
            String rest = row.entityId().substring(owner.length() + 1);
            if (row.entity() == HistoryEntity.ADR_LINK) {
                int colon = rest.indexOf(':');
                for (AdrRepository.LinkKind kind : AdrRepository.LinkKind.values()) {
                    if (colon > 0 && Objects.equals(kind.token(), rest.substring(0, colon))) {
                        found.add(new Item(row.project(), HistoryEntity.valueOf(kind.name()), rest.substring(colon + 1)));
                    }
                }
            } else if (row.entity() == HistoryEntity.ISSUE_RELATION) {
                int bar = rest.indexOf('|');
                found.add(new Item(row.project(), HistoryEntity.ISSUE, bar < 0 ? rest : rest.substring(0, bar)));
            } else if (otherKind != null) {
                found.add(new Item(row.project(), otherKind, rest));
            }
        }
        return found;
    }

    /** What a criterion link leads to, as the row or the row it corrects recorded it; null when neither did. */
    private static @Nullable HistoryEntity criterionEnd(Row row, Map<Long, Row> byId) {
        Row marked = row;
        while (marked != null && marked.correctsId() != null) {
            marked = byId.get(marked.correctsId());
        }
        if (marked == null) {
            return null;
        }
        Change kind = marked.change("kind");
        String token = kind.after() == null ? kind.before() : kind.after();
        if (Objects.equals(token, LinkKind.CRITERION_TASK.token())) {
            return HistoryEntity.TASK;
        }
        if (Objects.equals(token, LinkKind.CRITERION_ISSUE.token())) {
            return HistoryEntity.ISSUE;
        }
        return Objects.equals(token, LinkKind.CRITERION_SPEC.token()) ? HistoryEntity.SPEC : null;
    }

    /** The milestones with what they were called over time, and the links as they are now. */
    private static final class Ledger {

        private final Map<String, Milestone> byId = new HashMap<>();
        private final List<Rename> audited;
        /** The name each milestone had before its first rename; a milestone whose creation is in the history starts there. */
        private final Map<String, String> firstNames = new HashMap<>();
        private final Map<Item, Set<String>> linksNow;
        private final Map<Item, String> caseNumbers;

        Ledger(List<Milestone> all, List<Rename> audited, List<Row> rows, Map<Item, Set<String>> linksNow,
                Map<Item, String> caseNumbers) {
            this.audited = audited;
            this.linksNow = linksNow;
            this.caseNumbers = caseNumbers;
            all.forEach(milestone -> byId.put(milestone.id(), milestone));
            Map<String, Instant> firstRename = new HashMap<>();
            for (Row row : rows) {
                Change name = row.change("name");
                if (row.entity() == HistoryEntity.MILESTONE && !name.equals(Change.NONE) && !firstRename.containsKey(row.entityId())) {
                    firstRename.put(row.entityId(), row.at());
                    firstNames.put(row.entityId(), name.before() == null ? "" : name.before());
                }
            }
            for (Rename rename : audited) {
                Instant known = firstRename.get(rename.milestoneId());
                if (known == null || rename.at().isBefore(known)) {
                    firstRename.put(rename.milestoneId(), rename.at());
                    firstNames.put(rename.milestoneId(), rename.before());
                }
            }
            all.forEach(milestone -> firstNames.putIfAbsent(milestone.id(), milestone.name()));
        }

        boolean isLinkedNow(Item item, String milestoneId) {
            return linksNow.getOrDefault(item, Set.of()).contains(milestoneId);
        }

        /** The record by the id it has now: a test case that an upgrade gave a number has rows under both ids. */
        Item numbered(Item item) {
            return new Item(item.project(), item.kind(), caseNumbers.getOrDefault(item, item.id()));
        }

        boolean isOf(String milestoneId, String project) {
            Milestone milestone = byId.get(milestoneId);
            return milestone != null && Objects.equals(milestone.project(), project);
        }

        Names names() {
            return new Names(this);
        }
    }

    /** The names of the milestones as they were at a history row; the rows are visited in their order. */
    private static final class Names {

        private final Ledger ledger;
        private final Map<String, String> current;
        private final Map<String, Map<String, Set<String>>> ids = new HashMap<>();
        private final Deque<Rename> audited;

        Names(Ledger ledger) {
            this.ledger = ledger;
            this.current = new HashMap<>();
            this.audited = new ArrayDeque<>(ledger.audited);
            ledger.firstNames.forEach(this::rename);
        }

        void advanceTo(Row row) {
            while (!audited.isEmpty() && !audited.getFirst().at().isAfter(row.at())) {
                Rename rename = audited.removeFirst();
                rename(rename.milestoneId(), rename.after());
            }
            String name = row.change("name").after();
            if (row.entity() == HistoryEntity.MILESTONE && name != null) {
                rename(row.entityId(), name);
            }
        }

        private void rename(String milestoneId, String name) {
            Milestone milestone = ledger.byId.get(milestoneId);
            if (milestone == null) {
                return;
            }
            Map<String, Set<String>> ofProject = ids.computeIfAbsent(milestone.project(), _ -> new HashMap<>());
            String old = current.put(milestoneId, name);
            if (old != null) {
                ofProject.getOrDefault(old, new HashSet<>()).remove(milestoneId);
            }
            ofProject.computeIfAbsent(name, _ -> new HashSet<>()).add(milestoneId);
        }

        /** The name of the milestone, or null before its creation. */
        @Nullable String nameOf(String milestoneId) {
            String name = current.get(milestoneId);
            return name == null || name.isEmpty() ? null : name;
        }

        /** The milestone that has the name, or null when none or more than one has it. */
        @Nullable String idOf(String project, String name) {
            Set<String> found = ids.getOrDefault(project, Map.of()).getOrDefault(name, Set.of());
            return found.size() == 1 && !name.isEmpty() ? found.iterator().next() : null;
        }
    }

    /** The times in which each record was linked to a milestone, as the rows start and end the links. */
    @RequiredArgsConstructor
    private static final class Links {

        private final Ledger ledger;
        private final Map<Item, Map<String, Long>> open = new HashMap<>();
        private final Map<Item, List<Span>> spans = new HashMap<>();

        Map<Item, List<Span>> read(List<Row> rows) {
            Names names = ledger.names();
            for (Row row : rows) {
                names.advanceTo(row);
                if (row.entity() == HistoryEntity.TEST_CASE) {
                    readCase(row);
                } else if (hasOwnMilestones(row.entity())) {
                    Item item = new Item(row.project(), row.entity(), row.entityId());
                    end(item, resolve(row, names, ledger, true), row);
                    start(item, resolve(row, names, ledger, false), row);
                }
            }
            open.forEach((item, links) -> links.forEach((milestoneId, from) -> {
                if (ledger.isLinkedNow(item, milestoneId)) {
                    add(item, new Span(milestoneId, from, Long.MAX_VALUE));
                }
            }));
            return spans;
        }

        /** A link or unlink of a test case has the milestone as its owner; what is linked now is read from the links. */
        private void readCase(Row row) {
            String owner = row.ownerKey();
            Change milestone = row.change(MILESTONE);
            if (owner == null || !ledger.isOf(owner, row.project())) {
                return;
            }
            Item item = ledger.numbered(new Item(row.project(), HistoryEntity.TEST_CASE, row.entityId()));
            if (milestone.before() != null) {
                end(item, owner, row);
            } else if (milestone.after() != null) {
                start(item, owner, row);
            }
        }

        private void start(Item item, @Nullable String milestoneId, Row row) {
            if (milestoneId != null) {
                // a start that finds the link started already replaces it: an end between the two was not recorded
                open.computeIfAbsent(item, _ -> new TreeMap<>()).put(milestoneId, row.operation());
            }
        }

        private void end(Item item, @Nullable String milestoneId, Row row) {
            Long from = milestoneId == null ? null : open.getOrDefault(item, new TreeMap<>()).remove(milestoneId);
            if (from != null) {
                add(item, new Span(milestoneId, from, row.id()));
            }
        }

        private void add(Item item, Span span) {
            spans.computeIfAbsent(item, _ -> new ArrayList<>()).add(span);
        }

        private static boolean hasOwnMilestones(HistoryEntity entity) {
            return switch (entity) {
                case ISSUE, SPEC, TASK, CRITERION, ADR -> true;
                default -> false;
            };
        }
    }

    /** The rows that can be of a milestone, in the order they were written; the changes are read only where they can matter. */
    private List<Row> rows() {
        List<Row> rows = new ArrayList<>();
        String[] operation = {""};
        long[] first = {0L};
        jdbc.sql("SELECT id, occurred_at, author_id, operation_key, entity, entity_id, owner_key, project_id, corrects_id, "
                + "CASE WHEN changes LIKE '%\"milestone%' OR entity IN (:changesNeeded) THEN changes END AS changes "
                + "FROM history WHERE project_id IS NOT NULL AND entity IN (:kinds) ORDER BY id")
                .param("changesNeeded", List.of(HistoryEntity.MILESTONE.name(), HistoryEntity.CRITERION_LINK.name()))
                .param("kinds", KINDS)
                .query(rs -> {
                    long id = rs.getLong("id");
                    String key = rs.getString("author_id") + "\n" + rs.getString("operation_key");
                    if (!Objects.equals(key, operation[0])) {
                        operation[0] = key;
                        first[0] = id;
                    }
                    long corrects = rs.getLong("corrects_id");
                    Long correctsId = rs.wasNull() ? null : corrects;
                    rows.add(new Row(id, UtcTime.readPresent(rs, "occurred_at"), first[0],
                            HistoryEntity.valueOf(rs.getString("entity")), rs.getString("entity_id"), rs.getString("owner_key"),
                            rs.getString("project_id"), correctsId, changes(rs.getString("changes"))));
                });
        return rows;
    }

    /** The changes of one text field each; a field that holds anything else is left out. */
    private Map<String, Change> changes(@Nullable String stored) {
        if (stored == null) {
            return Map.of();
        }
        Map<String, Object> fields = json.readerForMapOf(Object.class).readValue(stored);
        Map<String, Change> out = new HashMap<>();
        for (String field : List.of(MILESTONE, MILESTONE_ID, "name", "kind")) {
            if (fields.get(field) instanceof List<?> pair && pair.size() == 2) {
                out.put(field, new Change(pair.getFirst() instanceof String before ? before : null,
                        pair.getLast() instanceof String after ? after : null));
            }
        }
        return out;
    }

    private List<Milestone> allMilestones() {
        return jdbc.sql("SELECT id, project_id, name FROM milestone")
                .query((rs, _) -> new Milestone(rs.getString(1), rs.getString(2), rs.getString(3))).list();
    }

    /**
     * The renames that only the owner's audit trail holds, oldest first. A detail that can be parted into the two names in more than
     * one way (a name holds the text that stands between them) tells no rename.
     */
    private List<Rename> auditedRenames() {
        List<Rename> renames = new ArrayList<>();
        jdbc.sql("SELECT occurred_at, detail FROM owner_audit WHERE operation = :operation AND detail IS NOT NULL ORDER BY id")
                .param("operation", OwnerAction.MILESTONE_RENAMED.name())
                .query(rs -> {
                    String detail = rs.getString("detail");
                    int from = detail.indexOf(RENAMED_FROM);
                    int to = detail.indexOf(RENAMED_TO);
                    int before = from + RENAMED_FROM.length();
                    int after = to + RENAMED_TO.length();
                    if (detail.startsWith(RENAMED_ID) && from > 0 && before <= to && to == detail.lastIndexOf(RENAMED_TO)
                            && after < detail.length() && detail.endsWith("\"")) {
                        renames.add(new Rename(detail.substring(RENAMED_ID.length(), from), UtcTime.readPresent(rs, "occurred_at"),
                                detail.substring(before, to), detail.substring(after, detail.length() - 1)));
                    }
                });
        renames.sort(Comparator.comparing(Rename::at));
        return renames;
    }

    private Map<Item, List<CaseLink>> casesLinkedNow() {
        Map<Item, List<CaseLink>> links = new HashMap<>();
        jdbc.sql("SELECT project_id, case_id, milestone_id, linked_at FROM test_case_milestone").query(rs -> {
            links.computeIfAbsent(new Item(rs.getString(1), HistoryEntity.TEST_CASE, rs.getString(2)), _ -> new ArrayList<>())
                    .add(new CaseLink(rs.getString(3), UtcTime.readPresent(rs, "linked_at")));
        });
        return links;
    }

    /** The milestones that each record is linked to now. */
    private Map<Item, Set<String>> linksNow(Map<Item, List<CaseLink>> cases) {
        Map<Item, Set<String>> links = new HashMap<>();
        for (HistoryEntity kind : List.of(HistoryEntity.ISSUE, HistoryEntity.SPEC, HistoryEntity.TASK, HistoryEntity.ADR)) {
            jdbc.sql("SELECT project_id, item_id, milestone_id FROM milestone_item WHERE item_kind = :kind")
                    .param("kind", kind.token()).query(rs -> {
                        links.computeIfAbsent(new Item(rs.getString(1), kind, rs.getString(2)), _ -> new HashSet<>())
                                .add(rs.getString(3));
                    });
        }
        jdbc.sql("SELECT project_id, id, milestone_id FROM milestone_criterion").query(rs -> {
            links.put(new Item(rs.getString(1), HistoryEntity.CRITERION, rs.getString(2)), Set.of(rs.getString(3)));
        });
        cases.forEach((item, linked) -> linked.forEach(
                link -> links.computeIfAbsent(item, _ -> new HashSet<>()).add(link.milestoneId())));
        return links;
    }

    /** The number that each test case has now, by the id that an earlier release gave it. */
    private Map<Item, String> caseNumbers() {
        Map<Item, String> numbers = new HashMap<>();
        jdbc.sql("SELECT project_id, prior_id, id FROM test_case WHERE prior_id IS NOT NULL").query(rs -> {
            numbers.put(new Item(rs.getString(1), HistoryEntity.TEST_CASE, rs.getString(2)), rs.getString(3));
        });
        return numbers;
    }

    private Map<String, String> milestonesById(String query) {
        Map<String, String> found = new HashMap<>();
        jdbc.sql(query).query(rs -> {
            found.put(rs.getString(1), rs.getString(2));
        });
        return found;
    }

    /** The targets of every verification record, by its id. */
    private Map<String, List<VerificationRepository.Target>> verificationTargets() {
        Map<String, List<VerificationRepository.Target>> found = new HashMap<>();
        jdbc.sql("SELECT verification_id, issue_id, spec_id, task_id FROM verification_target").query(rs -> {
            found.computeIfAbsent(rs.getString("verification_id"), _ -> new ArrayList<>()).add(VerificationRepository.target(rs));
        });
        return found;
    }
}
