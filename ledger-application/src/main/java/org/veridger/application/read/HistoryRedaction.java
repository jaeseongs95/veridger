// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.EntryMilestones;
import org.veridger.application.history.HistoryKey;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.EntityLookupRepository.TypedFound;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Link;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.ProjectId;

/**
 * Takes the ids of other projects out of history rows. A row belongs to one project and is always shown to whoever reads that
 * project, but it can name a record of another one: the far end of a link, the issue that an issue was merged into, the project
 * that a record came from. A reader who may not read that project sees {@link #HIDDEN} in the place of the id. The name of a
 * milestone of that project is hidden like its id. Only the fields that name a record are changed, never a text that somebody
 * wrote about it.
 */
@Component
public class HistoryRedaction {

    /** What stands in the place of an id that the reader may not see. */
    static final String HIDDEN = "(hidden)";

    private static final String MERGED_INTO = "merged_into";
    private static final String PROJECT_ID = "project_id";
    /**
     * The fields of a specification or criterion that name a record of its own project: its parent, and its milestone by the id and
     * by the name, which the changes and {@code before_data} call differently.
     */
    private static final List<String> OF_ITS_PROJECT = List.of("parent_id", "milestone_id", "milestone", "milestone_name");
    private static final List<String> REDACTED = Stream.concat(Stream.of(MERGED_INTO, PROJECT_ID), OF_ITS_PROJECT.stream()).toList();
    /** The fields of {@code before_data} that name the far end of a link, by the kind of the row. */
    private static final Map<HistoryEntity, List<String>> FAR_END = Map.of(
            HistoryEntity.ISSUE_TASK, List.of("task_id"),
            HistoryEntity.ISSUE_SPEC, List.of("spec_id"),
            HistoryEntity.SPEC_TASK, List.of("task_id"),
            HistoryEntity.ISSUE_RELATION, List.of("b"),
            HistoryEntity.CRITERION_LINK, List.of("task_id", "issue_id", "spec_id", "link_key"));

    /** What a row shows of its ids: the key and the two documents. */
    record Shown(String entityId, JsonDocument changes, @Nullable JsonDocument before) {
    }

    /** A record that a row names beside its own; {@code kind} is null when the row does not say what the record is. */
    private record Named(@Nullable HistoryEntity kind, String id) {
    }

    /** The far end of a link row and the key of the row with that end hidden. */
    private record FarEnd(Named record, String hiddenKey) {
    }

    private final EntityLookupRepository lookup;
    private final LedgerJson json;

    HistoryRedaction(EntityLookupRepository lookup, LedgerJson json) {
        this.lookup = lookup;
        this.json = json;
    }

    /**
     * What a reader of {@code projects} sees of {@code rows}, by history id. The records that all the rows name are looked up
     * at once.
     *
     * @param withBefore whether the reader gets {@code before_data}
     */
    Map<Long, Shown> forReaderOf(Set<ProjectId> projects, List<HistoryEntry> rows, boolean withBefore) {
        Map<Long, FarEnd> farEnds = new HashMap<>();
        Map<Long, List<Named>> merges = new HashMap<>();
        Set<String> ids = new HashSet<>();
        for (HistoryEntry row : rows) {
            Long id = Objects.requireNonNull(row.id(), "id");
            if (FAR_END.containsKey(row.entity())) {
                FarEnd end = farEnd(row);
                farEnds.put(id, end);
                ids.add(end.record().id());
            } else if (row.entity() == HistoryEntity.ISSUE) {
                List<Named> merged = texts(row, MERGED_INTO).stream()
                        .map(issue -> new Named(HistoryEntity.ISSUE, issue)).toList();
                merges.put(id, merged);
                merged.forEach(issue -> ids.add(issue.id()));
            }
        }
        Map<String, List<TypedFound>> records = new HashMap<>();
        lookup.findAny(ids).forEach(found -> records.computeIfAbsent(found.row().id(), _ -> new ArrayList<>()).add(found));

        Map<Long, Shown> shown = new HashMap<>();
        for (HistoryEntry row : rows) {
            Long id = Objects.requireNonNull(row.id(), "id");
            JsonDocument before = withBefore ? row.beforeData() : null;
            FarEnd end = farEnds.get(id);
            if (end != null) {
                shown.put(id, isReadable(end.record(), records, projects) ? new Shown(row.entityId(), row.changes(), before)
                        : new Shown(end.hiddenKey(), row.changes(), before == null ? null
                                : json.replaceTexts(before, Objects.requireNonNull(FAR_END.get(row.entity())), _ -> HIDDEN)));
            } else {
                Set<String> hidden = new HashSet<>();
                merges.getOrDefault(id, List.of()).stream().filter(issue -> !isReadable(issue, records, projects))
                        .forEach(issue -> hidden.add(issue.id()));
                texts(row, PROJECT_ID).stream()
                        .filter(project -> projects.stream().noneMatch(read -> Objects.equals(read.value(), project)))
                        .forEach(hidden::add);
                JsonDocument stored = row.beforeData();
                if (stored != null && json.texts(stored, PROJECT_ID).stream().anyMatch(hidden::contains)) {
                    // the parent or milestone that the record had there is a record of that project too
                    OF_ITS_PROJECT.forEach(field -> hidden.addAll(json.texts(stored, field)));
                }
                shown.put(id, new Shown(row.entityId(), without(row.changes(), hidden),
                        before == null ? null : without(before, hidden)));
            }
        }
        return shown;
    }

    /** Whether the record exists and is, whatever kind it can be, of a project of the reader. */
    private static boolean isReadable(Named record, Map<String, List<TypedFound>> records, Set<ProjectId> projects) {
        List<TypedFound> found = records.getOrDefault(record.id(), List.of()).stream()
                .filter(row -> record.kind() == null || record.kind() == row.entity()).toList();
        return !found.isEmpty() && found.stream().map(row -> row.row().projectId())
                .allMatch(project -> project != null && projects.contains(ProjectId.of(project)));
    }

    private JsonDocument without(JsonDocument document, Set<String> hidden) {
        return hidden.isEmpty() ? document : json.replaceTexts(document, REDACTED,
                text -> hidden.contains(text) ? HIDDEN : text);
    }

    /** What the row holds in {@code field}, its {@code before_data} included, whether or not the reader gets that document. */
    private List<String> texts(HistoryEntry row, String field) {
        List<String> texts = new ArrayList<>(json.texts(row.changes(), field));
        if (row.beforeData() != null) {
            texts.addAll(json.texts(row.beforeData(), field));
        }
        return texts;
    }

    /** The far end of a link row; a key that cannot be read could name anything, so all of it is hidden. */
    private FarEnd farEnd(HistoryEntry row) {
        // the correction of a criterion link does not say what the criterion was linked to: any kind of record it can be
        Optional<LinkKind> criterionKind = row.entity() == HistoryEntity.CRITERION_LINK
                ? json.read(row.changes(), ChangeSet.class).linkKind() : Optional.empty();
        boolean anyKind = row.entity() == HistoryEntity.CRITERION_LINK && criterionKind.isEmpty();
        Optional<? extends Link> link = switch (row.entity()) {
            case ISSUE_TASK -> HistoryKey.issueTask(row.entityId(), row.ownerKey());
            case ISSUE_SPEC -> HistoryKey.issueSpec(row.entityId(), row.ownerKey());
            case SPEC_TASK -> HistoryKey.specTask(row.entityId(), row.ownerKey());
            case ISSUE_RELATION -> HistoryKey.issueRelation(row.entityId(), row.ownerKey());
            case CRITERION_LINK -> HistoryKey.criterionLink(row.entityId(), row.ownerKey(),
                    criterionKind.orElse(LinkKind.CRITERION_TASK));
            default -> throw new IllegalStateException("not a link between records: " + row.entity());
        };
        return link.map(read -> {
            EntryMilestones.Item end = HistoryKey.ends(read)[1];
            return new FarEnd(new Named(anyKind ? null : end.kind(), end.id()), HistoryKey.withoutFarEnd(read, HIDDEN));
        }).orElseGet(() -> new FarEnd(new Named(row.entity(), row.entityId()), HIDDEN));
    }
}
