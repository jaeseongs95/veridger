// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.HistoryQueryRepository.Filter;
import org.veridger.database.repository.HistoryQueryRepository.PageMeta;
import org.veridger.database.repository.HistoryQueryRepository.Position;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.SchemaFiles;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/**
 * The project of a history row is the one it stores ({@code project_id}). The id of a spec or a release criterion is free text, so the key
 * {@code A|X|T} of a link row that stores neither its owner nor its project is the key of the link of {@code A} to {@code X|T}
 * and of the link of {@code A|X} to {@code T}: such a row belongs to no project, in every read that is limited to projects (the
 * list by project or by the projects of a reader, the milestone filter, the projects and milestones of a page, the attachment
 * check), and is never given to the entity whose id is the longest prefix of the key. The rows written before the columns got
 * their owner and project from the migrations (V28 and V30) wherever exactly one
 * entity could own them.
 */
@VeridgerKind("INT")
@DatabaseTest
class HistoryOwnerReadTest {

    private static final Instant T0 = LedgerTestContext.START;

    private static HistoryEntry insert(LedgerTestContext ctx, HistoryEntity entity, String key, @Nullable String ownerKey,
            @Nullable String attachmentId, @Nullable Project project) {
        IdAllocator ids = ctx.bean(IdAllocator.class);
        return ctx.tx(() -> ctx.bean(HistoryRepository.class).insert(new HistoryEntry(ids.next(Counter.HISTORY), T0,
                Seed.ALICE, Channel.AUTHOR.login(), ActorAssurance.DECLARED, entity, key, HistoryOp.LINK, null, null,
                JsonDocument.EMPTY_OBJECT, null, "a link of an older ledger", null, null, null,
                new OperationKey(UUID.randomUUID().toString()), null, attachmentId, ownerKey,
                project == null ? null : project.id().value())));
    }

    private static long historyId(HistoryEntry entry) {
        return Objects.requireNonNull(entry.id(), "inserted history id");
    }

    /** A milestone of {@code project} with the spec {@code spec} as its item. */
    private static String specMilestone(LedgerTestContext ctx, Project project, String spec) {
        MilestoneRepository milestones = ctx.bean(MilestoneRepository.class);
        String id = "ms-" + UUID.randomUUID().toString().substring(0, 8);
        ctx.txVoid(() -> {
            milestones.insert(project.id().value(), id, "r-" + id, null);
            milestones.linkItem(project.id().value(), HistoryEntity.SPEC, spec, id);
        });
        return id;
    }

    /** The rows among {@code rows} that the list limited to the projects of a reader returns. */
    private static List<Long> readable(HistoryQueryRepository history, List<Long> rows, Project... projects) {
        Set<ProjectId> allowed = Arrays.stream(projects).map(Project::id).collect(Collectors.toSet());
        return ids(history, new Filter(rows, null, null, List.of(), null, null, List.of(), List.of(), null, null, allowed));
    }

    /** The rows among {@code rows} that the list of one project returns, with the milestone filter when it is given. */
    private static List<Long> ofProject(HistoryQueryRepository history, List<Long> rows, Project project,
            @Nullable String milestoneId) {
        return history.positions(new Filter(rows, null, null, List.of(), null, project.id(), List.of(), List.of(), null, null),
                MaxRows.DEFAULT, DateQuery.NONE, null, milestoneId).rows().stream().map(Position::id).toList();
    }

    private static List<Long> ids(HistoryQueryRepository history, Filter filter) {
        return history.positions(filter, MaxRows.DEFAULT, DateQuery.NONE, null).rows().stream().map(Position::id).toList();
    }

    private static List<Long> unlimited(HistoryQueryRepository history, List<Long> rows) {
        return ids(history, new Filter(rows, null, null, List.of(), null, null, List.of(), List.of(), null, null));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9944")
    @Test
    @DisplayName("a link row without owner whose key is also the key of a link of a longer id of another project is read by neither project")
    void aRowWithoutOwnerIsNotGivenToTheLongestPrefix(LedgerTestContext ctx) {
        Seed seed = new Seed(ctx);
        Project p1 = seed.project();
        Project p2 = seed.project();
        String code = p1.code().value();
        // the decoy: the id of the spec of the other project continues the id of the spec of this one with |X
        String spec = code + "-A";
        String decoySpec = spec + "|X";
        seed.spec(p1, SpecId.of(spec), "the spec of the link", T0);
        seed.spec(p2, SpecId.of(decoySpec), "the decoy", T0);
        String gate = code + "-C";
        String decoyGate = gate + "|X";
        ctx.txVoid(() -> ctx.bean(MilestoneRepository.class).insert(p2.id().value(), "ms:" + p2.id().value() + ":r2", "r2", null));
        String specMilestone = specMilestone(ctx, p2, decoySpec);
        String gateMilestone = ctx.bean(MilestoneRepository.class).find(p2.id().value(), "r2").orElseThrow().id();
        String attachment = "att-" + UUID.randomUUID().toString().substring(0, 8);

        // the link of spec to X|T and of criterion to X|T, written before owner_key: their keys start with the decoys too
        HistoryEntry specLink = insert(ctx, HistoryEntity.SPEC_TASK, decoySpec + "|T", null, attachment, null);
        HistoryEntry gateLink = insert(ctx, HistoryEntity.CRITERION_LINK, decoyGate + "|T", null, attachment, null);
        // the same keys as rows that store their owner and project: the links of the decoys to T
        HistoryEntry ownedSpecLink = insert(ctx, HistoryEntity.SPEC_TASK, decoySpec + "|T", decoySpec, null, p2);
        HistoryEntry ownedGateLink = insert(ctx, HistoryEntity.CRITERION_LINK, decoyGate + "|T",
                decoyGate, null, p2);
        ctx.txVoid(() -> ctx.bean(HistoryMilestoneRepository.class).insert(List.of(
                new HistoryMilestoneRepository.Row(historyId(ownedSpecLink), specMilestone, p2.id().value(), "of the spec", T0),
                new HistoryMilestoneRepository.Row(historyId(ownedGateLink), gateMilestone, p2.id().value(), "r2", T0))));
        List<Long> withoutOwner = List.of(historyId(specLink), historyId(gateLink));
        List<Long> all = List.of(historyId(specLink), historyId(gateLink), historyId(ownedSpecLink),
                historyId(ownedGateLink));
        HistoryQueryRepository history = ctx.bean(HistoryQueryRepository.class);

        assertThat(readable(history, all, p2)).as("a reader of the project of the decoys only")
                .containsExactly(ownedSpecLink.id(), ownedGateLink.id());
        assertThat(readable(history, all, p1)).as("a reader of the project of the true owner, which the key cannot name")
                .isEmpty();
        assertThat(readable(history, all, p1, p2)).doesNotContainAnyElementsOf(withoutOwner);
        assertThat(ofProject(history, all, p2, null)).containsExactly(ownedSpecLink.id(), ownedGateLink.id());
        assertThat(ofProject(history, all, p1, null)).isEmpty();
        assertThat(ofProject(history, all, p2, specMilestone)).as("the milestone of the decoy spec")
                .containsExactly(ownedSpecLink.id());
        assertThat(ofProject(history, all, p2, gateMilestone)).as("the milestone of the decoy of the history")
                .containsExactly(ownedGateLink.id());
        assertThat(unlimited(history, all)).as("a read that is not limited to projects lists every row")
                .containsExactlyElementsOf(all);

        PageMeta meta = history.pageMeta(all);
        assertThat(meta.projects()).doesNotContainKeys(specLink.id(), gateLink.id())
                .containsEntry(historyId(ownedSpecLink), p2.id().value())
                .containsEntry(historyId(ownedGateLink), p2.id().value());
        assertThat(meta.milestones()).doesNotContainKeys(specLink.id(), gateLink.id())
                .containsKeys(ownedSpecLink.id(), ownedGateLink.id());

        assertThat(history.attachmentInProjects(attachment, List.of(p2.id().value()))).isFalse();
        assertThat(history.attachmentInProjects(attachment, List.of(p1.id().value()))).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9945")
    @Test
    @DisplayName("V28 stores the owner of a row that one spec can own, the reads then give it to that project, and a row that two specs can own stays without one")
    void theBackfillOwnsTheUniqueRowAndLeavesTheAmbiguousOne() {
        // a database of its own: the fill statements update every row without an owner
        try (LedgerTestContext own = LedgerTestContext.create()) {
            Seed seed = new Seed(own);
            Project p1 = seed.project();
            Project p2 = seed.project();
            String code = p1.code().value();
            String spec = code + "-A";
            String decoySpec = spec + "|X";
            seed.spec(p1, SpecId.of(spec), "the spec", T0);
            seed.spec(p2, SpecId.of(decoySpec), "the decoy", T0);
            // A|X|T is the link of A to X|T and the link of A|X to T: both tasks exist
            seed.task(p1, TaskId.of("X|" + code + "-T"), "the task of A");
            seed.task(p2, TaskId.of(code + "-T"), "the task of the decoy");
            seed.task(p1, TaskId.of(code + "-U"), "a task only A links");

            HistoryEntry ambiguous = insert(own, HistoryEntity.SPEC_TASK, decoySpec + "|" + code + "-T", null, null, null);
            HistoryEntry unique = insert(own, HistoryEntity.SPEC_TASK, spec + "|" + code + "-U", null, null, null);
            JdbcClient jdbc = own.jdbc();
            own.txVoid(() -> {
                // the statements of these rows only: those about the release criteria need tables that a later file drops
                SchemaFiles.statements("__history_owner_key.sql", "entity = 'SPEC_TASK' AND owner_key IS NULL")
                        .forEach(statement -> jdbc.sql(statement).update());
                SchemaFiles.statements("__query_tuning_indexes_and_history_project.sql", "entity = 'SPEC_TASK' AND project_id IS NULL")
                        .forEach(statement -> jdbc.sql(statement).update());
            });

            HistoryRepository rows = own.bean(HistoryRepository.class);
            HistoryEntry filled = rows.findById(historyId(unique)).orElseThrow();
            assertThat(filled.ownerKey()).isEqualTo(spec);
            assertThat(filled.projectId()).isEqualTo(p1.id().value());
            HistoryEntry left = rows.findById(historyId(ambiguous)).orElseThrow();
            assertThat(left.ownerKey()).as("two specs can own it").isNull();
            assertThat(left.projectId()).isNull();

            HistoryQueryRepository history = own.bean(HistoryQueryRepository.class);
            List<Long> both = List.of(historyId(ambiguous), historyId(unique));
            assertThat(readable(history, both, p1)).containsExactly(unique.id());
            assertThat(readable(history, both, p2)).as("not given to the longest id that prefixes the key").isEmpty();
            assertThat(ofProject(history, both, p2, null)).isEmpty();
            assertThat(history.pageMeta(both).projects()).containsOnlyKeys(unique.id());
            assertThat(unlimited(history, both)).containsExactlyElementsOf(both);
        }
    }
}
