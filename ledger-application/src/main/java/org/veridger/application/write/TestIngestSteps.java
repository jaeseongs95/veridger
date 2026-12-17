// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.application.ci.CiAuthService;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.tests.ingest.IngestFormatException;
import org.veridger.application.tests.ingest.IngestLimits;
import org.veridger.application.tests.ingest.IngestProblem;
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.application.tests.ingest.TestRecord;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;
import org.veridger.application.write.TestIngestFlow.Progress;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The database steps of an uploaded test file (the results of a run, or a manifest), each a short transaction of its own:
 * receiving a chunk, reading where a file stands, writing the shards of its run, sealing, failing or giving up the run or the
 * file, and purging a file. The files themselves
 * are written and deleted by {@link TestIngestFlow}, {@link TestIngestService} and {@link TestIngestReaper} outside these
 * transactions, so a commit that fails never leaves a file changed. It is not public: only those three call it, and its steps
 * work with rows of the repositories.
 */
@Service
@Transactional
@ConditionalOnAttachments
class TestIngestSteps {

    /** What a staged file that was given up is marked with. */
    static final String ABANDONED = "ABANDONED";

    private final WriteGate gate;
    private final CiAuthService ciAuth;
    private final Rows rows;
    private final TestIngestRepository ingests;
    private final TestRunRepository runs;
    private final TestCaseRepository caseRepo;
    private final TestIngestProperties limits;
    private final Clock clock;

    public TestIngestSteps(WriteGate gate, CiAuthService ciAuth, Rows rows, TestIngestRepository ingests,
            TestRunRepository runs, TestCaseRepository caseRepo, TestIngestProperties limits, Clock clock) {
        this.gate = gate;
        this.ciAuth = ciAuth;
        this.rows = rows;
        this.ingests = ingests;
        this.runs = runs;
        this.caseRepo = caseRepo;
        this.limits = limits;
        this.clock = clock;
    }

    /** A chunk recorded, or found recorded already ({@code kept} false: the stored copy is not needed). */
    record ChunkRecorded(Progress progress, boolean kept) {
    }

    /** What the file and its run stand at before the file is read. */
    record Start(AuthorId author, TestIngestRepository.Ingest file, TestRunRepository.Run run, boolean read) {
    }

    /** A file of a manifest about to be read, for its author. */
    record ManifestStart(AuthorId author, TestIngestRepository.Ingest file) {
    }

    // ---------------------------------------------------------------- transfer

    /** Where the transfer of the file stands, for its author. */
    @Transactional(readOnly = true)
    public Progress progress(AuthorId owner, String ingestId) {
        return progress(owner, ingestId, null);
    }

    /** Where the transfer of the file stands, for its author (checking CI credential liveness when CI-owned). */
    @Transactional(readOnly = true)
    public Progress progress(AuthorId owner, String ingestId, String ciCredentialId) {
        return progress(owned(owner, ingestId, ciCredentialId));
    }

    /** Checks the chunk against the file; a progress past {@code sequence} means the chunk was applied already. */
    @Transactional(readOnly = true)
    public Progress plan(AuthorId owner, String ingestId, long sequence, int length, Sha256 sha) {
        return plan(owner, ingestId, sequence, length, sha, null);
    }

    @Transactional(readOnly = true)
    public Progress plan(AuthorId owner, String ingestId, long sequence, int length, Sha256 sha, String ciCredentialId) {
        return planned(writable(owner, ingestId, ciCredentialId), sequence, length, sha);
    }

    /**
     * Records the chunk that is stored as {@code stored}, unless the same chunk was recorded meanwhile. The file is read again
     * under the lock of its project, the lock the reaper takes to give up a file: a chunk is recorded only while the file is
     * staged and not yet due, so no chunk row comes after the reaper listed the chunks it deletes.
     */
    public ChunkRecorded record(AuthorId owner, String ingestId, long sequence, int length, Sha256 sha,
            TestIngestStore.Stored stored) {
        return record(owner, ingestId, sequence, length, sha, stored, null);
    }

    public ChunkRecorded record(AuthorId owner, String ingestId, long sequence, int length, Sha256 sha,
            TestIngestStore.Stored stored, String ciCredentialId) {
        rows.pinProject(ProjectId.of(owned(owner, ingestId, ciCredentialId).projectId()));
        TestIngestRepository.Ingest file = writable(owner, ingestId, ciCredentialId);
        Progress planned = planned(file, sequence, length, sha);
        if (planned.chunks() > sequence) {
            return new ChunkRecorded(planned, false);
        }
        TestIngestRepository.Chunk chunk = new TestIngestRepository.Chunk((int) sequence, stored.storageKey(),
                stored.keyId(), length, sha.hex());
        if (!ingests.insertChunk(file.id(), chunk, now())) {
            throw new ConflictException(ConflictCode.ARTIFACT_CHUNK_CONFLICT, List.of(Long.toString(sequence + 1)));
        }
        return new ChunkRecorded(progress(file), true);
    }

    private Progress planned(TestIngestRepository.Ingest file, long sequence, int length, Sha256 sha) {
        TestIngestRepository.Received received = ingests.received(file.id());
        if (sequence == received.chunks() - 1L && Objects.equals(received.lastChunkSha256(), sha.hex())) {
            return progress(file, received);
        }
        if (sequence != received.chunks()) {
            throw new ConflictException(ConflictCode.ARTIFACT_CHUNK_CONFLICT, List.of(Integer.toString(received.chunks())));
        }
        if (received.bytes() + length > file.byteSize()) {
            throw new ConflictException(ConflictCode.ARTIFACT_HASH_MISMATCH, List.of());
        }
        return progress(file, received);
    }

    /** The file of the author, still staged and not yet given up, whose run (when it is a file of results) still waits for it. */
    private TestIngestRepository.Ingest writable(AuthorId owner, String ingestId, String ciCredentialId) {
        TestIngestRepository.Ingest file = owned(owner, ingestId, ciCredentialId);
        if (file.state() != TestIngestState.STAGED) {
            throw ValidationException.invalid("ingest_id", ValidationReason.TEST_INGEST_STATE, file.state().name());
        }
        requireNotDue(file);
        if (file.runId() == null) {
            return file;
        }
        TestRunState run = runs.run(file.runId()).map(TestRunRepository.Run::state).orElseThrow();
        if (run != TestRunState.OPEN) {
            throw ValidationException.invalid("ingest_id", ValidationReason.TEST_INGEST_STATE, run.name());
        }
        return file;
    }

    /**
     * The file of the author; another author's file is answered as one that does not exist. The author still holds the grant
     * or live CI credential that staged it: {@code test_upload} for a file of results, {@code test_sync} for a manifest.
     */
    private TestIngestRepository.Ingest owned(AuthorId owner, String ingestId, String ciCredentialId) {
        TestIngestRepository.Ingest file = ingests.find(ingestId)
                .filter(i -> Objects.equals(i.createdBy(), owner.value()))
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_ingest", ingestId)));
        if (AuthorId.isCiSessionId(owner.value())) {
            ciAuth.requireLive(owner, ciCredentialId, file.projectId(), file.milestoneId(), scope(file));
        } else {
            gate.requireLive(owner, new Target(ProjectId.of(file.projectId()), scope(file)));
        }
        return file;
    }

    private static Scope scope(TestIngestRepository.Ingest file) {
        return file.runId() == null ? Scope.TEST_SYNC : Scope.TEST_UPLOAD;
    }

    /** A staged file past {@code purge_after} is the reaper's: it takes no chunk and is not read. */
    private void requireNotDue(TestIngestRepository.Ingest file) {
        if (!file.purgeAfter().isAfter(now())) {
            throw new ConflictException(ConflictCode.ARTIFACT_EXPIRED, List.of(file.id()));
        }
    }

    private Progress progress(TestIngestRepository.Ingest file) {
        return progress(file, ingests.received(file.id()));
    }

    private static Progress progress(TestIngestRepository.Ingest file, TestIngestRepository.Received received) {
        long bytes = file.state() == TestIngestState.STAGED ? received.bytes() : file.byteSize();
        return new Progress(file.id(), file.state().name(), file.byteSize(), file.fileSha256(), bytes, received.chunks());
    }

    // ---------------------------------------------------------------- publish

    /**
     * The file of {@code ingestId} and its run, for the author {@code actor}, and whether the file was read already. The caller
     * is verified as every write verifies it, bound to the operation key of the call.
     */
    @Transactional(readOnly = true)
    public Start start(String actor, String operationKey, ProjectId project, String ingestId) {
        AuthorId author = gate.verifyAuthor(actor, operationKey);
        gate.requireLive(author, new Target(project, Scope.TEST_UPLOAD));
        return loadStart(author, project, ingestId);
    }

    /** CI-authenticated variant of {@link #start}: re-verifies the CI credential in the database before reading chunks. */
    @Transactional(readOnly = true)
    public Start startAsCi(CiCaller caller, ProjectId project, String ingestId) {
        caller.requireAccess(project.value(), Scope.TEST_UPLOAD);
        ciAuth.requireLive(caller.authorId(), caller.credentialId(), project.value(), caller.milestoneId(),
                Scope.TEST_UPLOAD);
        Start found = loadStart(caller.authorId(), project, ingestId);
        caller.requireMilestone(found.file().milestoneId());
        return found;
    }

    private Start loadStart(AuthorId author, ProjectId project, String ingestId) {
        TestIngestRepository.Ingest file = ingests.find(ingestId)
                .filter(i -> Objects.equals(i.projectId(), project.value())
                        && Objects.equals(i.createdBy(), author.value()) && i.runId() != null)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_ingest", ingestId)));
        TestRunRepository.Run run = runs.run(file.runId()).orElseThrow();
        if (run.state() == TestRunState.PUBLISHED
                || run.state() == TestRunState.SEALED && file.state() == TestIngestState.STAGED) {
            return new Start(author, file, run, true);
        }
        if (file.state() != TestIngestState.STAGED) {
            throw ValidationException.invalid("ingest_id", ValidationReason.TEST_INGEST_STATE, file.state().name());
        }
        if (run.state() != TestRunState.OPEN) {
            throw ValidationException.invalid("ingest_id", ValidationReason.TEST_INGEST_STATE, run.state().name());
        }
        requireNotDue(file);
        if (ingests.received(file.id()).bytes() != file.byteSize()) {
            throw new ConflictException(ConflictCode.ARTIFACT_INCOMPLETE, List.of(file.id()));
        }
        return new Start(author, file, run, false);
    }

    /**
     * The file of a manifest of {@code ingestId}, for the author {@code actor}, about to be read: staged with all its bytes, or
     * read already (PARSED, read again to answer the revision it made), and not yet due for purging. The caller is verified as
     * every write verifies it, bound to the operation key of the call.
     */
    @Transactional(readOnly = true)
    public ManifestStart startManifest(String actor, String operationKey, ProjectId project, String ingestId) {
        AuthorId author = gate.verifyAuthor(actor, operationKey);
        gate.requireLive(author, new Target(project, Scope.TEST_SYNC));
        return loadManifestStart(author, project, ingestId);
    }

    /** CI-authenticated variant of {@link #startManifest}: requires {@code test_sync} on a live OIDC exchange credential. */
    @Transactional(readOnly = true)
    public ManifestStart startManifestAsCi(CiCaller caller, ProjectId project, String ingestId) {
        caller.requireAccess(project.value(), Scope.TEST_SYNC);
        ciAuth.requireLive(caller.authorId(), caller.credentialId(), project.value(), caller.milestoneId(),
                Scope.TEST_SYNC);
        return loadManifestStart(caller.authorId(), project, ingestId);
    }

    private ManifestStart loadManifestStart(AuthorId author, ProjectId project, String ingestId) {
        TestIngestRepository.Ingest file = ingests.find(ingestId)
                .filter(i -> Objects.equals(i.projectId(), project.value())
                        && Objects.equals(i.createdBy(), author.value()) && i.runId() == null)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_ingest", ingestId)));
        if (file.state() != TestIngestState.STAGED && file.state() != TestIngestState.PARSED) {
            throw ValidationException.invalid("ingest_id", ValidationReason.TEST_INGEST_STATE, file.state().name());
        }
        requireNotDue(file);
        if (ingests.received(file.id()).bytes() != file.byteSize()) {
            throw new ConflictException(ConflictCode.ARTIFACT_INCOMPLETE, List.of(file.id()));
        }
        return new ManifestStart(author, file);
    }

    /** The file of a manifest that cannot be read failed, with the problem and its line; a file read already stays as it is. */
    public void failManifest(ManifestStart start, IngestProblem problem, long line) {
        rows.pinProject(ProjectId.of(start.file().projectId()));
        TestIngestRepository.Ingest file = ingests.find(start.file().id()).orElseThrow();
        if (file.state() == TestIngestState.STAGED) {
            ingests.markFailed(file.id(), IngestLimits.PARSER_VERSION, now().plus(limits.retention()), line > 0 ? line : null,
                    problem.name());
        }
    }

    /** The stored chunks of the file, in order. */
    @Transactional(readOnly = true)
    public List<TestIngestRepository.Chunk> chunks(String ingestId) {
        return ingests.chunks(ingestId);
    }

    /** Resolves results (by {@code case_id} or {@code test_ref}) against active cases linked to the run's milestone. */
    @Transactional(readOnly = true)
    public List<TestRunRepository.Result> resolve(TestRunRepository.Run run, List<TestRecord.ResultLine> lines) {
        Map<String, TestCaseRepository.Case> byRef = new HashMap<>();
        List<String> hashes = lines.stream().filter(l -> l.caseId() == null).map(l -> l.testRef().hash()).toList();
        if (!hashes.isEmpty()) {
            caseRepo.casesByRefHash(run.projectId(), hashes).values().forEach(c -> {
                if (c.testRef() != null) {
                    byRef.put(c.testRef(), c);
                }
            });
        }
        List<String> directIds = lines.stream().map(TestRecord.ResultLine::caseId).filter(Objects::nonNull).toList();
        Map<String, TestCaseRepository.Case> byId = directIds.isEmpty() ? Map.of() : caseRepo.cases(directIds);
        List<String> resolvedIds = new ArrayList<>(lines.size());
        for (TestRecord.ResultLine line : lines) {
            TestCaseRepository.Case found;
            if (line.caseId() != null) {
                found = byId.get(line.caseId());
                if (found != null && !Objects.equals(found.projectId(), run.projectId())) {
                    found = null;
                }
            } else {
                found = byRef.get(line.testRef().value());
                if (found != null && !Objects.equals(found.testRef(), line.testRef().value())) {
                    found = null;
                }
            }
            resolvedIds.add(found != null && found.state() == TestCaseState.ACTIVE ? found.id() : null);
        }
        Map<String, TestCaseRepository.MilestoneLink> links = caseRepo.milestoneLinksAmong(run.projectId(),
                run.milestoneId(), List.copyOf(new HashSet<>(resolvedIds.stream().filter(Objects::nonNull).toList())));
        List<TestRunRepository.Result> out = new ArrayList<>(lines.size());
        Set<String> seenCaseIds = new HashSet<>(lines.size());
        for (int i = 0; i < lines.size(); i++) {
            TestRecord.ResultLine line = lines.get(i);
            String id = resolvedIds.get(i);
            if (id == null || !links.containsKey(id)) {
                throw new IngestFormatException(IngestProblem.NOT_IN_PLAN, line.line());
            }
            if (!seenCaseIds.add(id)) {
                throw new IngestFormatException(IngestProblem.KEY_TWICE, line.line());
            }
            out.add(new TestRunRepository.Result(id, 1, line.outcome(), line.flaky(), line.attempts(),
                    line.durationMs(), line.message()));
        }
        out.sort(Comparator.comparing(TestRunRepository.Result::caseId));
        return out;
    }

    /**
     * Whether the shards the run holds fit the shards about to be written: each shard that is there is the planned one of its
     * number (the same rows, the same count). A call that goes on where an earlier one stopped keeps what it wrote. Shards and
     * results are written once and never deleted, so a run whose shards were written another way (another size of a shard,
     * another reader) cannot be completed: the caller gives it up with {@link #giveUp}.
     */
    @Transactional(readOnly = true)
    public boolean shardsFit(Start start, List<TestRunRepository.Shard> planned) {
        String runId = start.run().id();
        TestRunRepository.Run run = writableRun(runId);
        if (run.state() == TestRunState.SEALED) {
            return true;
        }
        Map<Integer, TestRunRepository.Shard> byNo = new HashMap<>();
        planned.forEach(p -> byNo.put(p.shardNo(), p));
        return runs.shardsOf(runId).stream().allMatch(there -> Objects.equals(byNo.get(there.shardNo()), there));
    }

    /**
     * Writes shard {@code shardNo} of the run, unless the same shard was written already. A shard of that number with other rows
     * means another call wrote the run another way meanwhile: it is refused, and a new call gives the run up
     * ({@link #shardsFit}).
     */
    public void writeShard(Start start, TestRunRepository.Shard planned, List<TestRunRepository.Result> shard) {
        String runId = start.run().id();
        rows.pinProject(ProjectId.of(start.run().projectId()));
        TestRunRepository.Run run = writableRun(runId);
        Optional<TestRunRepository.Shard> there = runs.shardsOf(runId).stream()
                .filter(s -> s.shardNo() == planned.shardNo()).findFirst();
        if (there.isPresent() || run.state() == TestRunState.SEALED) {
            if (!Objects.equals(there, Optional.of(planned))) {
                throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("test_run", runId));
            }
            return;
        }
        runs.insertShard(runId, planned.shardNo(), planned.payloadSha256(), planned.rowCount(), start.author().value(), now());
        runs.insertResults(runId, shard);
    }

    /** Seals the run once its {@code shards} are written; a run that another call sealed with the same shards stays as it is. */
    public void seal(Start start, int shards) {
        String runId = start.run().id();
        rows.pinProject(ProjectId.of(start.run().projectId()));
        TestRunRepository.Run run = writableRun(runId);
        if (run.state() == TestRunState.SEALED) {
            if (run.expectedShards() != shards || runs.shards(runId) != shards) {
                throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("test_run", runId));
            }
            return;
        }
        if (runs.shards(runId) != shards) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("test_run", runId));
        }
        if (!runs.move(run, TestRunState.SEALED, shards)) {
            throw new IllegalStateException("the run changed under its project lock: " + runId);
        }
    }

    /** The run, open or sealed by another call; any other state ends the writing of its shards. */
    private TestRunRepository.Run writableRun(String runId) {
        TestRunRepository.Run run = runs.run(runId).orElseThrow();
        if (run.state() != TestRunState.OPEN && run.state() != TestRunState.SEALED) {
            throw ValidationException.invalid("ingest_id", ValidationReason.TEST_INGEST_STATE, run.state().name());
        }
        return run;
    }

    /** The run failed to import and the file failed, with the problem and its line; nothing of the file is published. */
    public void fail(Start start, IngestProblem problem, long line) {
        end(start, TestRunState.FAILED_IMPORT, line > 0 ? line : null, problem.name());
    }

    /**
     * The shards of the run were written another way ({@link #shardsFit}): the run is given up and the file failed. Its shards
     * and results stay, as every shard and result does, so its run key is spent and a new run key starts again.
     */
    public void giveUp(Start start) {
        end(start, TestRunState.ABANDONED, null, ConflictCode.CONCURRENT_MODIFICATION.name());
    }

    private void end(Start start, TestRunState state, Long line, String problem) {
        rows.pinProject(ProjectId.of(start.run().projectId()));
        TestRunRepository.Run run = runs.run(start.run().id()).orElseThrow();
        if (run.state() == TestRunState.OPEN && runs.move(run, state, run.expectedShards())) {
            ingests.markFailed(start.file().id(), IngestLimits.PARSER_VERSION, now().plus(limits.retention()), line,
                    problem);
        }
    }

    // ---------------------------------------------------------------- purge

    /** The files due for purging at {@code now}, at most {@code batch}. */
    @Transactional(readOnly = true)
    public List<TestIngestRepository.Ingest> due(Instant now, int batch) {
        return ingests.due(now, batch);
    }

    /**
     * The first step of purging a file, under the lock of its project: true when the file is still due at {@code now}. A file
     * left staged is given up here (its run ABANDONED, the file FAILED), so from the commit of this step on no chunk of it is
     * recorded and its chunk rows are final; a file that was read meanwhile is not due any more and keeps its bytes.
     */
    public boolean fence(String id, Instant now) {
        rows.pinProject(ProjectId.of(ingests.find(id).orElseThrow().projectId()));
        TestIngestRepository.Ingest file = ingests.find(id).orElseThrow();
        if (file.state() == TestIngestState.PURGED || file.purgeAfter().isAfter(now)) {
            return false;
        }
        if (file.state() == TestIngestState.STAGED) {
            if (file.runId() != null) {
                runs.run(file.runId()).filter(r -> r.state() == TestRunState.OPEN || r.state() == TestRunState.SEALED)
                        .ifPresent(run -> runs.move(run, TestRunState.ABANDONED, run.expectedShards()));
            }
            ingests.markFailed(id, IngestLimits.PARSER_VERSION, now, null, ABANDONED);
        }
        return true;
    }

    /** The last step of purging a file, once its chunk files are deleted: the chunk rows go and the file is PURGED. */
    public void purge(String id) {
        rows.pinProject(ProjectId.of(ingests.find(id).orElseThrow().projectId()));
        TestIngestRepository.Ingest file = ingests.find(id).orElseThrow();
        if (file.state() == TestIngestState.PURGED) {
            return;
        }
        if (file.state() == TestIngestState.STAGED) {
            throw new IllegalStateException("a staged file is purged only after it was given up: " + id);
        }
        ingests.markPurged(id);
    }

    /** The storage keys among {@code keys} that no chunk row names. */
    @Transactional(readOnly = true)
    public List<String> unrecorded(List<String> keys) {
        Set<String> recorded = ingests.recordedKeys(keys);
        return keys.stream().filter(k -> !recorded.contains(k)).toList();
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
