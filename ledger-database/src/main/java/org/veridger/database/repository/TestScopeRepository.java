// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.value.IdOrder;

/**
 * The links of test cases to the records that they check ({@code test_link}), and the members of the test scope of the issues and
 * tasks ({@code test_scope_member}). A link names one case, or on an issue or a task it is a rule that picks cases by tag or kind
 * among the enabled cases linked to the milestone that judges the work; the members are what the links of an issue or a task give.
 * A link is written once and deleted when the author takes it away; the members of an owner are replaced whole each time they are
 * counted again. Like every repository it joins the transaction of its caller and opens none; the callers hold the row of the
 * project.
 */
@Repository
@Validated
@RequiredArgsConstructor
public class TestScopeRepository {

    /**
     * One link of a record. {@code milestoneId} is the milestone that judges an issue or a task and null for the other records;
     * {@code itemKey} and {@code itemText} name the item of a specification or a task that the case checks, as it read when the link
     * was made or carried; {@code carriedFrom} is the item that a carried link checked before; {@code ruleVerNo} is the version of a
     * work rule when the link was made.
     */
    public record Link(String projectId, String ownerEntity, String ownerId, @Positive int linkNo, @Nullable String milestoneId,
            TestSelectorMode mode, TestPatternKind kind, String pattern, @Nullable String itemKey, @Nullable String itemText,
            @Nullable String carriedFrom, @Nullable Long ruleVerNo, String linkedBy, Instant linkedAt) {

        /** Whether the link is a rule that picks cases, rather than the link of one case that it includes. */
        public boolean rule() {
            return kind != TestPatternKind.CASE || mode != TestSelectorMode.INCLUDE;
        }
    }

    /** An owner of links: a record, by the name of its {@code HistoryEntity}. */
    public record Owner(String entity, String id) {
    }

    private static final String LINK_COLUMNS = "project_id, owner_entity, owner_id, link_no, milestone_id, link_mode, "
            + "pattern_kind, pattern, item_key, item_text, carried_from, rule_ver_no, linked_by, linked_at";

    /** The start of a statement for the links of a milestone with one kind of pattern; the condition on the pattern follows. */
    private static final String LINKS_WITH_PATTERN = "SELECT " + LINK_COLUMNS + " FROM test_link WHERE project_id = :project "
            + "AND milestone_id = :milestone AND pattern_kind = ";
    private static final String LINKS_OF_CASE_AND_KIND = LINKS_WITH_PATTERN + ":caseKind AND pattern = :case UNION ALL "
            + LINKS_WITH_PATTERN + ":kindKind AND pattern = :kind";
    private static final String IN_ORDER_OF_OWNER = " ORDER BY owner_entity, owner_id, link_no";
    private static final String MATCHING = LINKS_OF_CASE_AND_KIND + IN_ORDER_OF_OWNER;
    private static final String LINKS_OF_TAGS = LINKS_WITH_PATTERN + ":tagKind AND pattern IN (:tags)";
    private static final String MATCHING_WITH_TAGS = LINKS_OF_CASE_AND_KIND + " UNION ALL " + LINKS_OF_TAGS + IN_ORDER_OF_OWNER;

    private static final int BATCH = 1000;
    private static final List<String> MEMBER_COLUMNS = List.of("owner_entity", "owner_id", "case_id", "project_id",
            "milestone_id");
    /** The primary key of {@code test_scope_member}, its only unique key. */
    private static final List<String> MEMBER_KEY = List.of("owner_entity", "owner_id", "case_id");

    private final JdbcClient jdbc;
    private final JdbcTemplate batchJdbc;
    private final SqlBuilder sqlBuilder;

    // ---- links

    /**
     * The links of an owner in a project in the order of their number. A work rule of a rule set for all projects is an owner in
     * each of them, with links of its own there.
     */
    public List<Link> links(String project, Owner owner) {
        return jdbc.sql("SELECT " + LINK_COLUMNS + " FROM test_link WHERE project_id = :project AND owner_entity = :entity "
                + "AND owner_id = :id ORDER BY link_no")
                .param("project", project).param("entity", owner.entity()).param("id", owner.id())
                .query((rs, _) -> linkRow(rs)).list();
    }

    /** The links in a project of the owners of a kind among {@code ids}, by owner, each list in the order of the number. */
    public Map<Owner, List<Link>> linksOf(String project, String entity, Collection<String> ids) {
        Map<Owner, List<Link>> out = new LinkedHashMap<>();
        InLists.read(List.copyOf(ids), chunk -> jdbc.sql("SELECT " + LINK_COLUMNS + " FROM test_link WHERE project_id = :project "
                + "AND owner_entity = :entity AND owner_id IN (:ids) ORDER BY owner_id, link_no")
                .param("project", project).param("entity", entity).param("ids", chunk).query((rs, _) -> linkRow(rs)).list())
                .forEach(l -> out.computeIfAbsent(new Owner(l.ownerEntity(), l.ownerId()), _ -> new ArrayList<>()).add(l));
        return out;
    }

    /** The links of the owners in a milestone, by owner, each list in the order of the number. */
    public Map<Owner, List<Link>> linksOfMilestone(String project, String milestone) {
        Map<Owner, List<Link>> out = new LinkedHashMap<>();
        jdbc.sql("SELECT " + LINK_COLUMNS + " FROM test_link WHERE project_id = :project AND milestone_id = :milestone "
                + "ORDER BY owner_entity, owner_id, link_no")
                .param("project", project).param("milestone", milestone).query((rs, _) -> linkRow(rs)).list()
                .forEach(l -> out.computeIfAbsent(new Owner(l.ownerEntity(), l.ownerId()), _ -> new ArrayList<>()).add(l));
        return out;
    }

    /**
     * The links of a milestone that match one case, by owner: those that name it, those of a tag it carries and those of its kind,
     * to include it or to take it out. Each is read by its own condition on the pattern, so no other link is read.
     */
    public Map<Owner, List<Link>> linksMatching(String project, String milestone, String caseId, String kindCode,
            Collection<String> tags) {
        List<List<String>> chunks = InLists.chunks(tags);
        JdbcClient.StatementSpec spec = jdbc.sql(chunks.isEmpty() ? MATCHING : MATCHING_WITH_TAGS)
                .param("project", project).param("milestone", milestone)
                .param("caseKind", TestPatternKind.CASE.name()).param("case", caseId)
                .param("kindKind", TestPatternKind.KIND.name()).param("kind", kindCode);
        if (!chunks.isEmpty()) {
            spec = spec.param("tagKind", TestPatternKind.TAG.name()).param("tags", chunks.getFirst());
        }
        List<Link> found = new ArrayList<>(spec.query((rs, _) -> linkRow(rs)).list());
        if (chunks.size() > 1) {
            // the further tags are read by themselves, so that no link of the case or of its kind comes twice
            for (List<String> chunk : chunks.subList(1, chunks.size())) {
                found.addAll(jdbc.sql(LINKS_OF_TAGS).param("project", project).param("milestone", milestone)
                        .param("tagKind", TestPatternKind.TAG.name()).param("tags", chunk)
                        .query((rs, _) -> linkRow(rs)).list());
            }
            found.sort(Comparator.comparing(Link::ownerEntity).thenComparing(Link::ownerId).thenComparingInt(Link::linkNo));
        }
        Map<Owner, List<Link>> out = new LinkedHashMap<>();
        found.forEach(l -> out.computeIfAbsent(new Owner(l.ownerEntity(), l.ownerId()), _ -> new ArrayList<>()).add(l));
        return out;
    }

    /** The owners whose scope holds a case and whose links read {@code milestone}. */
    public Set<Owner> holdersWithLinks(String project, String milestone, String caseId) {
        return new LinkedHashSet<>(jdbc.sql("SELECT m.owner_entity, m.owner_id FROM test_scope_member m "
                + "WHERE m.project_id = :project AND m.case_id = :case AND EXISTS (SELECT 1 FROM test_link l "
                + "WHERE l.project_id = m.project_id AND l.owner_entity = m.owner_entity AND l.owner_id = m.owner_id "
                + "AND l.milestone_id = :milestone) ORDER BY m.owner_entity, m.owner_id")
                .param("project", project).param("case", caseId).param("milestone", milestone)
                .query((rs, _) -> new Owner(rs.getString(1), rs.getString(2))).list());
    }

    /** The number the next link of an owner in a project takes: one more than the highest it has there. */
    public int nextLinkNo(String project, Owner owner) {
        Integer max = jdbc.sql("SELECT MAX(link_no) FROM test_link WHERE project_id = :project AND owner_entity = :entity "
                + "AND owner_id = :id")
                .param("project", project).param("entity", owner.entity()).param("id", owner.id()).query(Integer.class)
                .optional().orElse(0);
        return max + 1;
    }

    /** The links of a project that name one of the cases by its number, in the order of the owner and of their number. */
    public List<Link> linksOfCases(String project, Collection<String> caseIds) {
        return InLists.read(List.copyOf(caseIds), chunk -> jdbc.sql("SELECT " + LINK_COLUMNS + " FROM test_link "
                + "WHERE project_id = :project AND pattern_kind = :kind AND pattern IN (:ids) "
                + "ORDER BY owner_entity, owner_id, link_no")
                .param("project", project).param("kind", TestPatternKind.CASE.name()).param("ids", chunk)
                .query((rs, _) -> linkRow(rs)).list());
    }

    /** The ids of the cases of a project that some link names by its number. */
    public Set<String> linkedCases(String project) {
        return new LinkedHashSet<>(jdbc.sql("SELECT DISTINCT pattern FROM test_link WHERE project_id = :project "
                + "AND pattern_kind = :kind AND link_mode = :mode ORDER BY pattern")
                .param("project", project).param("kind", TestPatternKind.CASE.name())
                .param("mode", TestSelectorMode.INCLUDE.name()).query((rs, _) -> rs.getString(1)).list());
    }

    public void insertLink(@Valid Link l) {
        jdbc.sql("INSERT INTO test_link (" + LINK_COLUMNS + ") VALUES (:project, :entity, :owner, :no, :milestone, :mode, :kind, "
                + ":pattern, :itemKey, :itemText, :carriedFrom, :ruleVer, :by, :at)")
                .param("project", l.projectId()).param("entity", l.ownerEntity()).param("owner", l.ownerId())
                .param("no", l.linkNo()).param("milestone", l.milestoneId()).param("mode", l.mode().name())
                .param("kind", l.kind().name()).param("pattern", l.pattern()).param("itemKey", l.itemKey())
                .param("itemText", l.itemText()).param("carriedFrom", l.carriedFrom()).param("ruleVer", l.ruleVerNo())
                .param("by", l.linkedBy()).param("at", UtcTime.toDb(l.linkedAt())).update();
    }

    /**
     * Writes each of these links in the place of the one that has its owner and number, {@value #BATCH} links per batch.
     */
    public void replaceLinks(List<@Valid Link> links) {
        batchJdbc.batchUpdate("DELETE FROM test_link WHERE project_id = ? AND owner_entity = ? AND owner_id = ? AND link_no = ?",
                links, BATCH, (ps, l) -> {
                    ps.setString(1, l.projectId());
                    ps.setString(2, l.ownerEntity());
                    ps.setString(3, l.ownerId());
                    ps.setInt(4, l.linkNo());
                });
        batchJdbc.batchUpdate("INSERT INTO test_link (" + LINK_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                links, BATCH, (ps, l) -> {
                    ps.setString(1, l.projectId());
                    ps.setString(2, l.ownerEntity());
                    ps.setString(3, l.ownerId());
                    ps.setInt(4, l.linkNo());
                    ps.setString(5, l.milestoneId());
                    ps.setString(6, l.mode().name());
                    ps.setString(7, l.kind().name());
                    ps.setString(8, l.pattern());
                    ps.setString(9, l.itemKey());
                    ps.setString(10, l.itemText());
                    ps.setString(11, l.carriedFrom());
                    ps.setObject(12, l.ruleVerNo(), Types.BIGINT);
                    ps.setString(13, l.linkedBy());
                    ps.setObject(14, UtcTime.toDb(l.linkedAt()));
                });
    }

    /**
     * Points a link at another item of its record, which it checks from now on; {@code from} is the item it checked before (none
     * when it named no item). Whether there was such a link.
     */
    public boolean carry(String project, Owner owner, int linkNo, String itemKey, String itemText, @Nullable String from) {
        return jdbc.sql("UPDATE test_link SET item_key = :key, item_text = :text, carried_from = :from "
                + "WHERE project_id = :project AND owner_entity = :entity AND owner_id = :id AND link_no = :no")
                .param("key", itemKey).param("text", itemText).param("from", from).param("project", project)
                .param("entity", owner.entity()).param("id", owner.id()).param("no", linkNo).update() == 1;
    }

    /** Has every link of an owner read another milestone. The number, the item and the rule of each link stay. */
    public void moveLinks(String project, Owner owner, String milestone) {
        jdbc.sql("UPDATE test_link SET milestone_id = :milestone "
                + "WHERE project_id = :project AND owner_entity = :entity AND owner_id = :id")
                .param("milestone", milestone).param("project", project).param("entity", owner.entity())
                .param("id", owner.id()).update();
    }

    /** Deletes one link of an owner in a project; whether there was one. */
    public boolean deleteLink(String project, Owner owner, int linkNo) {
        return jdbc.sql("DELETE FROM test_link WHERE project_id = :project AND owner_entity = :entity AND owner_id = :id "
                + "AND link_no = :no")
                .param("project", project).param("entity", owner.entity()).param("id", owner.id()).param("no", linkNo)
                .update() == 1;
    }

    // ---- membership

    /** The cases of the scope of an owner, in the order of their numbers. */
    public Set<String> members(Owner owner) {
        List<String> found = new ArrayList<>(jdbc.sql("SELECT case_id FROM test_scope_member WHERE owner_entity = :entity "
                + "AND owner_id = :id")
                .param("entity", owner.entity()).param("id", owner.id()).query((rs, _) -> rs.getString(1)).list());
        found.sort(IdOrder.BY_NUMBER);
        return new LinkedHashSet<>(found);
    }

    /** How many cases are in the scope of an owner. */
    public int memberCount(Owner owner) {
        return jdbc.sql("SELECT COUNT(*) FROM test_scope_member WHERE owner_entity = :entity AND owner_id = :id")
                .param("entity", owner.entity()).param("id", owner.id()).query(Integer.class).single();
    }

    /** The issues and tasks whose current test scope includes each of the cases, by case, ordered by entity and id. */
    public Map<String, List<Owner>> ownersOfCases(String project, Collection<String> caseIds) {
        Map<String, List<Owner>> out = new LinkedHashMap<>();
        InLists.read(List.copyOf(caseIds), chunk -> jdbc.sql("SELECT case_id, owner_entity, owner_id FROM test_scope_member "
                + "WHERE project_id = :project AND case_id IN (:ids) ORDER BY case_id, owner_entity, LENGTH(owner_id), owner_id")
                .param("project", project).param("ids", chunk)
                .query((rs, _) -> Map.entry(rs.getString(1), new Owner(rs.getString(2), rs.getString(3)))).list())
                .forEach(e -> out.computeIfAbsent(e.getKey(), _ -> new ArrayList<>()).add(e.getValue()));
        return out;
    }

    /** Those of the cases that are in the scopes of the owners in a milestone of the project, by owner. */
    public Map<Owner, List<String>> membersOfMilestone(String project, String milestone, Collection<String> caseIds) {
        Map<Owner, List<String>> out = new LinkedHashMap<>();
        InLists.read(List.copyOf(caseIds), chunk -> jdbc.sql("SELECT owner_entity, owner_id, case_id FROM test_scope_member "
                + "WHERE project_id = :project AND milestone_id = :milestone AND case_id IN (:ids) "
                + "ORDER BY owner_entity, owner_id, case_id")
                .param("project", project).param("milestone", milestone).param("ids", chunk)
                .query((rs, _) -> Map.entry(new Owner(rs.getString(1), rs.getString(2)), rs.getString(3))).list())
                .forEach(e -> out.computeIfAbsent(e.getKey(), _ -> new ArrayList<>()).add(e.getValue()));
        return out;
    }

    /**
     * The cases that the records of {@code entity} among {@code ids} name, by owner: the cases of their links that include one
     * case and those of their test scopes, in one statement per part of the list; a record that names none is left out.
     */
    public Map<Owner, Set<String>> namedCasesOf(String project, String entity, Collection<String> ids) {
        Map<Owner, Set<String>> out = new LinkedHashMap<>();
        InLists.read(List.copyOf(ids), chunk -> jdbc.sql("SELECT owner_id, pattern FROM test_link WHERE project_id = :project "
                + "AND owner_entity = :entity AND owner_id IN (:ids) AND link_mode = :include AND pattern_kind = :caseKind "
                + "UNION SELECT owner_id, case_id FROM test_scope_member WHERE owner_entity = :entity AND owner_id IN (:ids) "
                + "ORDER BY 1, 2")
                .param("project", project).param("entity", entity).param("ids", chunk)
                .param("include", TestSelectorMode.INCLUDE.name()).param("caseKind", TestPatternKind.CASE.name())
                .query((rs, _) -> Map.entry(rs.getString(1), rs.getString(2))).list())
                .forEach(e -> out.computeIfAbsent(new Owner(entity, e.getKey()), _ -> new LinkedHashSet<>()).add(e.getValue()));
        return out;
    }

    /** The cases of the scopes of the records of {@code entity}, by owner; a record without a scope is left out. */
    public Map<Owner, Set<String>> membersOf(String entity, Collection<String> ids) {
        Map<Owner, Set<String>> out = new LinkedHashMap<>();
        InLists.read(List.copyOf(ids), chunk -> jdbc.sql("SELECT owner_id, case_id FROM test_scope_member WHERE owner_entity = :entity "
                + "AND owner_id IN (:ids) ORDER BY owner_id, case_id").param("entity", entity).param("ids", chunk)
                .query((rs, _) -> Map.entry(rs.getString(1), rs.getString(2))).list())
                .forEach(e -> out.computeIfAbsent(new Owner(entity, e.getKey()), _ -> new LinkedHashSet<>()).add(e.getValue()));
        return out;
    }

    /** The links of the records of a project of the kinds {@code entities}, by owner, each list in the order of the number. */
    public Map<Owner, List<Link>> linksOfProject(String project, Collection<String> entities) {
        if (entities.isEmpty()) {
            return Map.of();
        }
        Map<Owner, List<Link>> out = new LinkedHashMap<>();
        jdbc.sql("SELECT " + LINK_COLUMNS + " FROM test_link WHERE project_id = :project AND owner_entity IN (:entities) "
                + "ORDER BY owner_entity, owner_id, link_no")
                .param("project", project).param("entities", List.copyOf(entities)).query((rs, _) -> linkRow(rs)).list()
                .forEach(l -> out.computeIfAbsent(new Owner(l.ownerEntity(), l.ownerId()), _ -> new ArrayList<>()).add(l));
        return out;
    }

    /** Those of the cases that are in the scope of an owner. */
    public Set<String> membersAmong(Owner owner, Collection<String> caseIds) {
        return new LinkedHashSet<>(InLists.read(List.copyOf(caseIds), chunk -> jdbc.sql("SELECT case_id FROM test_scope_member "
                + "WHERE owner_entity = :entity AND owner_id = :id AND case_id IN (:ids) ORDER BY case_id")
                .param("entity", owner.entity()).param("id", owner.id()).param("ids", chunk)
                .query((rs, _) -> rs.getString(1)).list()));
    }

    /** Replaces the membership of an owner with {@code caseIds} in the milestone. Only the rows that differ are written. */
    public void replaceMembers(Owner owner, String project, String milestone, Collection<String> caseIds) {
        jdbc.sql("DELETE FROM test_scope_member WHERE owner_entity = :entity AND owner_id = :id "
                + "AND milestone_id <> :milestone")
                .param("entity", owner.entity()).param("id", owner.id()).param("milestone", milestone).update();
        Set<String> wanted = new LinkedHashSet<>(caseIds);
        Set<String> present = members(owner);
        changeMembers(owner, project, milestone, wanted.stream().filter(caseId -> !present.contains(caseId)).toList(),
                present.stream().filter(caseId -> !wanted.contains(caseId)).toList());
    }

    /** The cases that each scope holds in a milestone, by owner. */
    public Map<Owner, Set<String>> membersOfMilestone(String project, String milestone) {
        Map<Owner, Set<String>> out = new LinkedHashMap<>();
        jdbc.sql("SELECT owner_entity, owner_id, case_id FROM test_scope_member "
                + "WHERE project_id = :project AND milestone_id = :milestone ORDER BY owner_entity, owner_id, case_id")
                .param("project", project).param("milestone", milestone)
                .query((rs, _) -> Map.entry(new Owner(rs.getString(1), rs.getString(2)), rs.getString(3))).list()
                .forEach(e -> out.computeIfAbsent(e.getKey(), _ -> new LinkedHashSet<>()).add(e.getValue()));
        return out;
    }

    /** Takes out of the scopes of {@code owners} every case that they hold in a milestone other than {@code milestone}. */
    public void removeMembersOfOtherMilestones(Collection<Owner> owners, String milestone) {
        owners.stream().collect(Collectors.groupingBy(Owner::entity, LinkedHashMap::new,
                Collectors.mapping(Owner::id, Collectors.toList())))
                .forEach((entity, ids) -> InLists.chunks(ids).forEach(chunk -> jdbc
                        .sql("DELETE FROM test_scope_member WHERE owner_entity = :entity AND owner_id IN (:ids) "
                                + "AND milestone_id <> :milestone")
                        .param("entity", entity).param("ids", chunk).param("milestone", milestone).update()));
    }

    /** Puts cases that are not in the scope of an owner into it, and takes others out. */
    public void changeMembers(Owner owner, String project, String milestone, List<String> gained, List<String> lost) {
        changeMembers(project, milestone, Map.of(owner, gained), Map.of(owner, lost));
    }

    /** As {@link #changeMembers(Owner, String, String, List, List)} for many scopes, in one batch of each kind of change. */
    public void changeMembers(String project, String milestone, Map<Owner, List<String>> gained,
            Map<Owner, List<String>> lost) {
        batchJdbc.batchUpdate("DELETE FROM test_scope_member WHERE owner_entity = ? AND owner_id = ? AND case_id = ?",
                memberRows(lost), BATCH, (ps, row) -> {
                    ps.setString(1, row.getKey().entity());
                    ps.setString(2, row.getKey().id());
                    ps.setString(3, row.getValue());
                });
        batchJdbc.batchUpdate("INSERT INTO test_scope_member (owner_entity, owner_id, case_id, project_id, milestone_id) "
                + "VALUES (?, ?, ?, ?, ?)", memberRows(gained), BATCH, (ps, row) -> {
                    ps.setString(1, row.getKey().entity());
                    ps.setString(2, row.getKey().id());
                    ps.setString(3, row.getValue());
                    ps.setString(4, project);
                    ps.setString(5, milestone);
                });
    }

    private static List<Map.Entry<Owner, String>> memberRows(Map<Owner, List<String>> byOwner) {
        return byOwner.entrySet().stream()
                .flatMap(of -> of.getValue().stream().map(caseId -> Map.entry(of.getKey(), caseId))).toList();
    }

    /** Adds a single case to an owner's scope membership if not already present. */
    public void addMember(Owner owner, String project, String milestone, String caseId) {
        sqlBuilder.generateInsertUnlessKey("test_scope_member", MEMBER_COLUMNS, MEMBER_KEY).insert(jdbc, statement -> statement
                .param("owner_entity", owner.entity()).param("owner_id", owner.id()).param("case_id", caseId)
                .param("project_id", project).param("milestone_id", milestone));
    }

    /** Removes a single case from an owner's scope membership. */
    public void removeMember(Owner owner, String caseId) {
        jdbc.sql("DELETE FROM test_scope_member WHERE owner_entity = :entity AND owner_id = :id AND case_id = :case")
                .param("entity", owner.entity()).param("id", owner.id()).param("case", caseId).update();
    }

    /** Removes a case from all scope memberships in a milestone. */
    public void removeCaseFromMilestone(String project, String milestone, String caseId) {
        jdbc.sql("DELETE FROM test_scope_member WHERE project_id = :project AND milestone_id = :milestone "
                + "AND case_id = :case")
                .param("project", project).param("milestone", milestone).param("case", caseId).update();
    }

    private static Link linkRow(ResultSet rs) throws SQLException {
        return new Link(rs.getString("project_id"), rs.getString("owner_entity"), rs.getString("owner_id"),
                rs.getInt("link_no"), rs.getString("milestone_id"), TestSelectorMode.valueOf(rs.getString("link_mode")),
                TestPatternKind.valueOf(rs.getString("pattern_kind")), rs.getString("pattern"), rs.getString("item_key"),
                rs.getString("item_text"), rs.getString("carried_from"), rs.getObject("rule_ver_no", Long.class),
                rs.getString("linked_by"), Objects.requireNonNull(UtcTime.read(rs, "linked_at")));
    }
}
