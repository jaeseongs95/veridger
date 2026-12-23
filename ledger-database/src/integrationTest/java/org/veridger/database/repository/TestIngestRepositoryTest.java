// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.TestIngestRepository.Chunk;
import org.veridger.database.repository.TestIngestRepository.Ingest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;

/** The uploaded files of test results and manifests and the chunks of their bytes. The budget of kept bytes and the files due for deletion are counted over every project, so the tests of this class share a database of their own and empty its upload tables before each test. */
@VeridgerKind("INT")
class TestIngestRepositoryTest {

    private static final Instant T0 = Instant.parse("2026-12-10T09:00:00.125000Z");
    private static final String SHA = "d".repeat(64);

    private static @Nullable LedgerTestContext ctx;
    private static @Nullable TestIngestRepository ingests;
    private static @Nullable String project;
    private static @Nullable String milestone;
    private static @Nullable List<String> runIds;

    private static <T> T tx(Supplier<T> work) {
        LedgerTestContext current = ctx;
        if (current == null) {
            throw new IllegalStateException("ctx");
        }
        return current.tx(work);
    }

    private static void txVoid(Runnable work) {
        LedgerTestContext current = ctx;
        if (current == null) {
            throw new IllegalStateException("ctx");
        }
        current.txVoid(work);
    }

    private static TestIngestRepository ingests() {
        return Objects.requireNonNull(ingests, "ingests");
    }

    private static String project() {
        return Objects.requireNonNull(project, "project");
    }

    private static String milestone() {
        return Objects.requireNonNull(milestone, "milestone");
    }

    private static List<String> runIds() {
        return Objects.requireNonNull(runIds, "runIds");
    }

    @BeforeAll
    static void openDatabase() {
        LedgerTestContext created = LedgerTestContext.create();
        ctx = created;
        ingests = created.bean(TestIngestRepository.class);
        Project createdProject = new Seed(created).project();
        project = createdProject.id().value();
        milestone = project + "|1.0";
        runIds = List.of(createdProject.code().value() + "-TR-0001", createdProject.code().value() + "-TR-0002");
        created.txVoid(() -> {
            created.bean(MilestoneRepository.class).insert(project(), milestone(), "1.0", null);
            TestRunRepository runs = created.bean(TestRunRepository.class);
            for (int n = 0; n < runIds().size(); n++) {
                runs.insertRun(new TestRunRepository.Run(runIds().get(n), project(), milestone(), n + 1, "rk-" + n, SHA, "linux",
                        TestRunSource.LOCAL, null, null, null, 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0, "claude:alice", T0, null, 0));
            }
        });
    }

    @AfterAll
    static void closeDatabase() {
        if (ctx != null) {
            ctx.close();
        }
    }

    @BeforeEach
    void emptyTables() {
        LedgerTestContext current = ctx;
        if (current == null) {
            throw new IllegalStateException("ctx");
        }
        JdbcClient jdbc = current.bean(JdbcClient.class);
        current.txVoid(() -> {
            jdbc.sql("DELETE FROM test_ingest_file WHERE ingest_id IN (SELECT id FROM test_ingest WHERE project_id = :project)")
                    .param("project", project()).update();
            jdbc.sql("DELETE FROM test_ingest WHERE project_id = :project").param("project", project()).update();
        });
    }

    private static Ingest results(String id, String runId, Instant createdAt, long size) {
        Ingest ingest = new Ingest(id, project(), milestone(), runId, SHA, size, TestIngestFormat.JUNIT_XML, "junit-1", TestIngestState.STAGED,
                null, null, "claude:alice", createdAt, createdAt.plus(Duration.ofDays(1)));
        insert(ingest);
        return ingest;
    }

    private static Ingest manifest(String id, @Nullable String milestoneId, @Nullable String targets, boolean unlink,
            String author, Instant createdAt) {
        Ingest ingest = new Ingest(id, project(), milestoneId, null, SHA, 100, TestIngestFormat.MANIFEST_NDJSON, "manifest-1",
                TestIngestState.STAGED, null, null, author, createdAt, createdAt.plus(Duration.ofHours(1)), targets, unlink);
        insert(ingest);
        return ingest;
    }

    private static void insert(Ingest ingest) {
        txVoid(() -> ingests().insert(ingest));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7464")
    @Test
    @DisplayName("a file reads back whole; the latest file of a run, and of several runs, is the newest one, a tie by id")
    void theLatestFileOfARun() {
        Ingest first = results("i-1", runIds().getFirst(), T0, 10);
        Ingest again = results("i-2", runIds().get(0), T0.plusSeconds(5), 10);
        Ingest tie = results("i-3", runIds().get(0), T0.plusSeconds(5), 10);
        Ingest other = results("i-4", runIds().get(1), T0, 10);

        assertThat(ingests().find("i-1")).contains(first);
        assertThat(ingests().find("none")).isEmpty();
        assertThat(ingests().ofRun(project(), runIds().get(0))).contains(tie);
        assertThat(ingests().latestOfRuns(project(), List.of(runIds().get(0), runIds().get(1), "no-run")))
                .containsExactlyInAnyOrderEntriesOf(Map.of(runIds().get(0), tie, runIds().get(1), other));
        assertThat(ingests().ofRun(project(), "no-run")).isEmpty();
        assertThat(ingests().ofRun("no-project", runIds().get(0))).isEmpty();
        assertThat(again.createdAt()).isEqualTo(tie.createdAt());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7465")
    @Test
    @DisplayName("a staged manifest is found again by its author, hash, size, milestone, target milestones and unlink flag, the "
            + "latest first; any other value finds nothing")
    void aStagedManifestIsFoundAgain() {
        manifest("m-old", null, null, false, "claude:alice", T0);
        Ingest latest = manifest("m-new", null, null, false, "claude:alice", T0.plusSeconds(1));
        Ingest scoped = manifest("m-ms", milestone(), "[\"1.0\"]", true, "claude:alice", T0);

        assertThat(ingests().stagedManifest(project(), null, "claude:alice", SHA, 100)).contains(latest);
        assertThat(ingests().stagedManifest(project(), milestone(), "[\"1.0\"]", true, "claude:alice", SHA, 100)).contains(scoped);
        assertThat(ingests().stagedManifest(project(), milestone(), "[\"1.0\"]", false, "claude:alice", SHA, 100)).isEmpty();
        assertThat(ingests().stagedManifest(project(), milestone(), null, true, "claude:alice", SHA, 100)).isEmpty();
        assertThat(ingests().stagedManifest(project(), null, "codex:bob", SHA, 100)).isEmpty();
        assertThat(ingests().stagedManifest(project(), null, "claude:alice", SHA, 101)).isEmpty();
        assertThat(ingests().stagedManifest(project(), null, "claude:alice", "e".repeat(64), 100)).isEmpty();

        txVoid(() -> ingests().markParsed("m-new", "manifest-2", T0.plusSeconds(60)));
        assertThat(ingests().stagedManifest(project(), null, "claude:alice", SHA, 100)).map(Ingest::id).contains("m-old");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7466")
    @Test
    @DisplayName("the staged files are counted per project and per author while they have not expired")
    void stagedFilesAreCounted() {
        manifest("m-1", null, null, false, "claude:alice", T0);
        manifest("m-2", null, null, false, "codex:bob", T0);
        manifest("m-3", null, null, false, "claude:alice", T0.minus(Duration.ofHours(2)));
        results("r-1", runIds().getFirst(), T0, 10);
        txVoid(() -> ingests().markFailed("r-1", "junit-2", T0.plusSeconds(60), 7L, "not XML"));

        assertThat(ingests().stagedInProject(project(), T0.plusSeconds(1))).isEqualTo(2);
        assertThat(ingests().stagedByAuthor("claude:alice", T0.plusSeconds(1))).isEqualTo(1);
        assertThat(ingests().stagedByAuthor("codex:bob", T0.plusSeconds(1))).isEqualTo(1);
        assertThat(ingests().stagedInProject(project(), T0.plus(Duration.ofHours(1)))).isZero();
        assertThat(ingests().find("r-1").orElseThrow()).extracting(Ingest::state, Ingest::errorLine, Ingest::errorText,
                Ingest::parserVersion).containsExactly(TestIngestState.FAILED, 7L, "not XML", "junit-2");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7467")
    @Test
    @DisplayName("the chunks of a file are recorded once per number and read in order; what was received sums their bytes and names "
            + "the hash of the last; the recorded storage keys are found among others")
    void theChunksOfAFile() {
        results("r-1", runIds().getFirst(), T0, 30);
        assertThat(ingests().received("r-1")).isEqualTo(new TestIngestRepository.Received(0, 0, null));
        txVoid(() -> {
            assertThat(ingests().insertChunk("r-1", new Chunk(1, "key-b", "k1", 20, "b".repeat(64)), T0)).isTrue();
            assertThat(ingests().insertChunk("r-1", new Chunk(0, "key-a", "k1", 10, "a".repeat(64)), T0)).isTrue();
        });
        assertThat(tx(() -> {
            boolean inserted = ingests().insertChunk("r-1", new Chunk(1, "key-c", "k1", 20, "c".repeat(64)), T0);
            assertThat(ingests().chunks("r-1")).hasSize(2);
            return inserted;
        })).as("duplicate (ingest_id, chunk_no) skips cleanly and leaves the transaction usable").isFalse();
        assertThatThrownBy(() -> tx(() ->
                ingests().insertChunk("r-1", new Chunk(2, "key-a", "k1", 10, "a".repeat(64)), T0)))
                .as("a colliding storage_key (uq_test_ingest_file_key) still fails")
                .isInstanceOf(DuplicateKeyException.class);

        assertThat(ingests().chunks("r-1")).extracting(Chunk::chunkNo, Chunk::storageKey).containsExactly(tuple(0, "key-a"),
                tuple(1, "key-b"));
        assertThat(ingests().received("r-1")).isEqualTo(new TestIngestRepository.Received(30, 2, "b".repeat(64)));
        assertThat(ingests().recordedKeys(List.of("key-a", "key-b", "key-z"))).containsExactlyInAnyOrder("key-a", "key-b");
        assertThat(ingests().recordedKeys(List.of())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7468")
    @Test
    @DisplayName("the kept bytes are those of every file not purged; purging deletes the chunks and keeps the row; the files due are "
            + "those past their retention, oldest first, at most as many as asked for")
    void keptBytesAndPurging() {
        results("r-1", runIds().get(0), T0, 30);
        results("r-2", runIds().get(1), T0.plusSeconds(10), 50);
        tx(() -> ingests().insertChunk("r-1", new Chunk(0, "key-1", "k1", 30, "a".repeat(64)), T0));
        assertThat(ingests().keptBytes()).isEqualTo(80);

        Instant later = T0.plus(Duration.ofDays(2));
        assertThat(ingests().due(later, 10)).extracting(Ingest::id).containsExactly("r-1", "r-2");
        assertThat(ingests().due(later, 1)).extracting(Ingest::id).containsExactly("r-1");
        assertThat(ingests().due(T0, 10)).isEmpty();

        txVoid(() -> ingests().markPurged("r-1"));
        assertThat(ingests().find("r-1").orElseThrow().state()).isEqualTo(TestIngestState.PURGED);
        assertThat(ingests().chunks("r-1")).isEmpty();
        assertThat(ingests().keptBytes()).isEqualTo(50);
        assertThat(ingests().due(later, 10)).extracting(Ingest::id).containsExactly("r-2");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7469")
    @Test
    @DisplayName("a file that is no longer staged is neither parsed nor failed again")
    void onlyAStagedFileIsRead() {
        results("r-1", runIds().getFirst(), T0, 30);
        txVoid(() -> ingests().markParsed("r-1", "junit-2", T0.plusSeconds(60)));

        assertThatThrownBy(() -> txVoid(() -> ingests().markFailed("r-1", "junit-2", T0, null, null)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("r-1");
        assertThatThrownBy(() -> txVoid(() -> ingests().markParsed("r-1", "junit-2", T0)))
                .isInstanceOf(IllegalStateException.class);
    }
}
