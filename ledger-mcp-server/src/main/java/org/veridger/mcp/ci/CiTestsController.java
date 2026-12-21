// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.ci;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentTransferProperties;
import org.veridger.application.ci.CiAuthService;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.write.TestIngestService;
import org.veridger.application.write.TestManifestService;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.WriteResult;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.TestIngestKind;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.value.OperationKey;
import org.veridger.mcp.upload.TestIngestTickets;

/**
 * Bearer-authenticated CI HTTP endpoints for staging test files, publishing test results, and (when permitted by an
 * OIDC trust policy with a protected condition) syncing test manifests. Every request carries the caller's
 * {@code operation_key}; a refusal is answered by {@link org.veridger.mcp.security.McpHttpExceptionAdvice}, as on every
 * HTTP endpoint of the server.
 */
@RestController
public class CiTestsController {

    private static final String DEFAULT_CI_REASON = "CI automated test submission";
    /** The wire name of the operation key in the bodies of this API, and the path of its refusal. */
    static final String OPERATION_KEY = "operation_key";

    public record IngestRequest(
            @JsonProperty("project_id") @Nullable String projectId,
            @JsonProperty("milestone_id") @Nullable String milestoneId,
            @JsonProperty("milestone") @Nullable String milestone,
            @JsonProperty("milestone_ids") @Nullable List<String> milestoneIds,
            @JsonProperty("milestones") @Nullable List<String> milestones,
            @JsonProperty("unlink_missing") @Nullable Boolean unlinkMissing,
            @JsonProperty("kind") @Nullable String kind,
            @JsonProperty("run_key") @Nullable String runKey,
            @JsonProperty("environment") @Nullable String environment,
            @JsonProperty("format") @Nullable String format,
            @JsonProperty("size") @Nullable Long size,
            @JsonProperty("sha256") @Nullable String sha256,
            @JsonProperty("operation_key") @Nullable String operationKey,
            @JsonProperty("reason") @Nullable String reason) {
    }

    public record IngestResponse(
            @JsonProperty("ingest_id") String ingestId,
            @JsonProperty("run_id") @Nullable String runId,
            @JsonProperty("project_id") String projectId,
            @JsonProperty("milestone_id") @Nullable String milestoneId,
            @JsonProperty("milestone_ids") List<String> milestoneIds,
            @JsonProperty("state") String state,
            @JsonProperty("size") long size,
            @JsonProperty("received_bytes") long receivedBytes,
            @JsonProperty("sha256") String sha256,
            @JsonProperty("format") String format,
            @JsonProperty("upload_ticket") @Nullable String uploadTicket,
            @JsonProperty("expires_at") @Nullable Instant expiresAt,
            @JsonProperty("transfer_url") @Nullable String transferUrl,
            @JsonProperty("chunk_bytes") @Nullable Integer chunkBytes) {
    }

    public record ResultItem(
            @JsonProperty("case_id") @Nullable String caseId,
            @JsonProperty("test_ref") @Nullable String testRef,
            @JsonProperty("outcome") @Nullable String outcome,
            @JsonProperty("flaky") @Nullable Boolean flaky,
            @JsonProperty("attempts") @Nullable Integer attempts,
            @JsonProperty("duration_ms") @Nullable Long durationMs,
            @JsonProperty("message") @Nullable String message) {
    }

    public record ResultsRequest(
            @JsonProperty("project_id") @Nullable String projectId,
            @JsonProperty("milestone_id") @Nullable String milestoneId,
            @JsonProperty("milestone") @Nullable String milestone,
            @JsonProperty("run_key") @Nullable String runKey,
            @JsonProperty("environment") @Nullable String environment,
            @JsonProperty("ingest_id") @Nullable String ingestId,
            @JsonProperty("results") @Nullable List<@Nullable ResultItem> results,
            @JsonProperty("operation_key") @Nullable String operationKey,
            @JsonProperty("reason") @Nullable String reason) {
    }

    public record ResultsResponse(
            @JsonProperty("project_id") String projectId,
            @JsonProperty("milestone_id") String milestoneId,
            @JsonProperty("run_id") String runId,
            @JsonProperty("run_key") String runKey,
            @JsonProperty("replayed") boolean replayed,
            @JsonProperty("pass") int pass,
            @JsonProperty("fail") int fail,
            @JsonProperty("error") int error,
            @JsonProperty("skip") int skip,
            @JsonProperty("flaky") int flaky,
            @JsonProperty("state") String state,
            @JsonProperty("author") String author) {
    }

    public record CaseItem(
            @JsonProperty("kind") @Nullable String kind,
            @JsonProperty("test_ref") @Nullable String testRef,
            @JsonProperty("title") @Nullable String title,
            @JsonProperty("purpose") @Nullable String purpose,
            @JsonProperty("preconditions") @Nullable String preconditions,
            @JsonProperty("steps") @Nullable String steps,
            @JsonProperty("expected_result") @Nullable String expectedResult,
            @JsonProperty("priority") @Nullable String priority,
            @JsonProperty("framework") @Nullable String framework,
            @JsonProperty("path") @Nullable String path,
            @JsonProperty("tags") @Nullable List<String> tags,
            @JsonProperty("disabled") @Nullable Boolean disabled) {
    }

    public record RenameItem(
            @JsonProperty("from") @Nullable String from,
            @JsonProperty("to") @Nullable String to) {
    }

    public record SyncRequest(
            @JsonProperty("project_id") @Nullable String projectId,
            @JsonProperty("milestone_id") @Nullable String milestoneId,
            @JsonProperty("milestone") @Nullable String milestone,
            @JsonProperty("milestone_ids") @Nullable List<String> milestoneIds,
            @JsonProperty("milestones") @Nullable List<String> milestones,
            @JsonProperty("unlink_missing") @Nullable Boolean unlinkMissing,
            @JsonProperty("ingest_id") @Nullable String ingestId,
            @JsonProperty("source_ref") @Nullable String sourceRef,
            @JsonProperty("cases") @Nullable List<@Nullable CaseItem> cases,
            @JsonProperty("renames") @Nullable List<@Nullable RenameItem> renames,
            @JsonProperty("operation_key") @Nullable String operationKey,
            @JsonProperty("reason") @Nullable String reason) {
    }

    public record SyncResponse(
            @JsonProperty("project_id") String projectId,
            @JsonProperty("milestone_ids") List<String> milestoneIds,
            @JsonProperty("total_cases") int totalCases,
            @JsonProperty("new_cases") int newCases,
            @JsonProperty("updated_cases") int updatedCases,
            @JsonProperty("linked") int linked,
            @JsonProperty("unlinked") int unlinked,
            @JsonProperty("renamed") int renamed,
            @JsonProperty("disabled") int disabled,
            @JsonProperty("author") String author) {
    }

    private final CiAuthService ciAuth;
    private final TestSyncService syncService;
    private final ObjectProvider<TestIngestService> ingestService;
    private final ObjectProvider<TestManifestService> manifestService;
    private final ObjectProvider<TestIngestTickets> tickets;
    private final ObjectProvider<AttachmentTransferProperties> transfer;
    private final Clock clock;

    public CiTestsController(CiAuthService ciAuth, TestSyncService syncService,
            ObjectProvider<TestIngestService> ingestService, ObjectProvider<TestManifestService> manifestService,
            ObjectProvider<TestIngestTickets> tickets, ObjectProvider<AttachmentTransferProperties> transfer,
            Clock clock) {
        this.ciAuth = ciAuth;
        this.syncService = syncService;
        this.ingestService = ingestService;
        this.manifestService = manifestService;
        this.tickets = tickets;
        this.transfer = transfer;
        this.clock = clock;
    }

    @PostMapping(path = CiApiSecurityConfiguration.TESTS_INGEST_PATH,
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<IngestResponse> ingest(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody @Nullable IngestRequest req) {
        CiCaller caller = requireCaller(authorization);
        if (req == null) {
            throw ValidationException.invalid("ingest", ValidationReason.REQUIRED);
        }
        String projectId = effectiveProject(caller, req.projectId());
        String opKey = requireOperationKey(req.operationKey());
        String reason = defaultReason(req.reason());
        TestIngestKind kind = TestIngestKind.parseOrDefault("kind", req.kind());
        TestResultsCommand.UploadInput upload = new TestResultsCommand.UploadInput(req.size(), req.sha256(),
                req.format());
        return switch (kind) {
            case MANIFEST -> {
                // a manifest file is synced like the inline cases of /sync: to the union of the four milestone keys
                TestSyncCommand cmd = new TestSyncCommand(opKey, projectId, req.milestoneId(), req.milestone(),
                        req.milestoneIds(), req.milestones(), req.unlinkMissing(), null, null, upload, null, null,
                        reason);
                WriteResult.TestSyncResult staged = syncService.syncAsCi(caller, cmd);
                String msId = staged.milestoneIds().isEmpty() ? null : staged.milestoneIds().getFirst();
                yield ResponseEntity.ok()
                        .header(HttpHeaders.CACHE_CONTROL, "no-store")
                        .body(toIngestResponse(caller, staged.projectId(), msId, staged.milestoneIds(), null,
                                staged.upload()));
            }
            case RESULTS -> {
                // a run belongs to one milestone: the keys of a manifest name no run
                List<String> reqMilestoneIds = req.milestoneIds();
                List<String> reqMilestones = req.milestones();
                refuseForResults("milestone_ids", reqMilestoneIds != null && !reqMilestoneIds.isEmpty());
                refuseForResults("milestones", reqMilestones != null && !reqMilestones.isEmpty());
                refuseForResults("unlink_missing", req.unlinkMissing() != null);
                TestResultsCommand cmd = new TestResultsCommand(opKey, projectId, req.milestoneId(), req.milestone(),
                        req.runKey(), req.environment(), null, upload, null, reason);
                WriteResult.TestResultsResult staged = syncService.resultsAsCi(caller, cmd);
                yield ResponseEntity.ok()
                        .header(HttpHeaders.CACHE_CONTROL, "no-store")
                        .body(toIngestResponse(caller, staged.projectId(), staged.milestoneId(),
                                List.of(staged.milestoneId()),
                                staged.runId(), staged.upload()));
            }
        };
    }

    private static void refuseForResults(String key, boolean given) {
        if (given) {
            throw ValidationException.invalid(key, ValidationReason.EXISTS_ONLY_FOR,
                    "kind=" + TestIngestKind.MANIFEST.token());
        }
    }

    @PostMapping(path = CiApiSecurityConfiguration.TESTS_RESULTS_PATH,
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ResultsResponse> results(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody @Nullable ResultsRequest req) {
        CiCaller caller = requireCaller(authorization);
        if (req == null) {
            throw ValidationException.invalid("results", ValidationReason.REQUIRED);
        }
        String projectId = effectiveProject(caller, req.projectId());
        String opKey = requireOperationKey(req.operationKey());
        String reason = defaultReason(req.reason());
        List<TestResultsCommand.ResultInput> items = mapResults(req.results());
        TestResultsCommand cmd = new TestResultsCommand(opKey, projectId, req.milestoneId(), req.milestone(),
                req.runKey(), req.environment(), items, null, req.ingestId(), reason);
        WriteResult.TestResultsResult res;
        if (req.ingestId() != null && !req.ingestId().isBlank()) {
            TestIngestService ingest = ingestService.getIfAvailable();
            if (ingest == null) {
                throw ValidationException.invalid("ingest_id", ValidationReason.TEST_INGEST_OFF);
            }
            res = ingest.publishAsCi(caller, cmd);
        } else {
            res = syncService.resultsAsCi(caller, cmd);
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new ResultsResponse(res.projectId(), res.milestoneId(), res.runId(), res.runKey(),
                        res.replayed(), res.pass(), res.fail(), res.error(), res.skip(), res.flaky(), res.state(),
                        res.author()));
    }

    @PostMapping(path = CiApiSecurityConfiguration.TESTS_SYNC_PATH,
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SyncResponse> sync(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody @Nullable SyncRequest req) {
        CiCaller caller = requireCaller(authorization);
        if (req == null) {
            throw ValidationException.invalid("sync", ValidationReason.REQUIRED);
        }
        String projectId = effectiveProject(caller, req.projectId());
        String opKey = requireOperationKey(req.operationKey());
        String reason = defaultReason(req.reason());
        List<TestSyncCommand.CaseInput> cases = mapCases(req.cases());
        List<TestSyncCommand.RenameInput> renames = mapRenames(req.renames());
        TestSyncCommand cmd = new TestSyncCommand(opKey, projectId, req.milestoneId(), req.milestone(),
                req.milestoneIds(), req.milestones(), req.unlinkMissing(), cases, renames, null, req.ingestId(),
                req.sourceRef(), reason);
        WriteResult.TestSyncResult res;
        if (req.ingestId() != null && !req.ingestId().isBlank()) {
            TestManifestService manifest = manifestService.getIfAvailable();
            if (manifest == null) {
                throw ValidationException.invalid("ingest_id", ValidationReason.TEST_INGEST_OFF);
            }
            res = manifest.syncAsCi(caller, cmd);
        } else {
            res = syncService.syncAsCi(caller, cmd);
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new SyncResponse(res.projectId(), res.milestoneIds(), res.totalCases(), res.newCases(),
                        res.updatedCases(), res.linked(), res.unlinked(), res.renamed(), res.disabled(), res.author()));
    }

    private CiCaller requireCaller(@Nullable String authorization) {
        String bearer = CiOidcExchangeController.extractBearer(authorization);
        return ciAuth.authenticateBearer(bearer)
                .orElseThrow(() -> new TrustException(TrustCode.CI_CREDENTIAL_INVALID, List.of()));
    }

    private static String effectiveProject(CiCaller caller, @Nullable String requestedProject) {
        if (requestedProject == null || requestedProject.isBlank()) {
            return caller.projectId();
        }
        return requestedProject.strip();
    }

    /**
     * The operation key of the request as the caller chose it: one key per logical run, sent again unchanged on a retry, so
     * the retry replays the stored answer, like {@code operationKey} of the write tools. The server never
     * makes a key up: a missing or blank key is VALIDATION_FAILED on {@code operation_key}, a key longer than
     * {@link OperationKey#MAX_LENGTH} characters as well, before anything is read or written.
     */
    private static String requireOperationKey(@Nullable String given) {
        if (given == null) {
            throw ValidationException.invalid(OPERATION_KEY, ValidationReason.REQUIRED);
        }
        return OperationKey.find(given).map(OperationKey::value).orElseThrow(() -> ValidationException.invalid(
                OPERATION_KEY, ValidationReason.MUST_BE_CHARS_RANGE, Integer.toString(OperationKey.MIN_LENGTH),
                Integer.toString(OperationKey.MAX_LENGTH)));
    }

    private static String defaultReason(@Nullable String given) {
        return given == null || given.isBlank() ? DEFAULT_CI_REASON : given.strip();
    }

    private static @Nullable List<TestResultsCommand.ResultInput> mapResults(@Nullable List<@Nullable ResultItem> raw) {
        if (raw == null) {
            return null;
        }
        List<TestResultsCommand.ResultInput> out = new ArrayList<>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            ResultItem r = raw.get(i);
            if (r == null) {
                throw ValidationException.invalid("results[" + i + "]", ValidationReason.REQUIRED);
            }
            out.add(new TestResultsCommand.ResultInput(r.caseId(), r.testRef(), r.outcome(), r.flaky(), r.attempts(),
                    r.durationMs(), r.message()));
        }
        return List.copyOf(out);
    }

    private static @Nullable List<TestSyncCommand.CaseInput> mapCases(@Nullable List<@Nullable CaseItem> raw) {
        if (raw == null) {
            return null;
        }
        List<TestSyncCommand.CaseInput> out = new ArrayList<>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            CaseItem c = raw.get(i);
            if (c == null) {
                throw ValidationException.invalid("cases[" + i + "]", ValidationReason.REQUIRED);
            }
            out.add(new TestSyncCommand.CaseInput(c.kind(), c.testRef(), c.title(), c.purpose(), c.preconditions(),
                    c.steps(), c.expectedResult(), c.priority(), c.framework(), c.path(), c.tags(), c.disabled()));
        }
        return List.copyOf(out);
    }

    private static @Nullable List<TestSyncCommand.RenameInput> mapRenames(@Nullable List<@Nullable RenameItem> raw) {
        if (raw == null) {
            return null;
        }
        List<TestSyncCommand.RenameInput> out = new ArrayList<>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            RenameItem r = raw.get(i);
            if (r == null) {
                throw ValidationException.invalid("renames[" + i + "]", ValidationReason.REQUIRED);
            }
            out.add(new TestSyncCommand.RenameInput(r.from(), r.to()));
        }
        return List.copyOf(out);
    }

    private IngestResponse toIngestResponse(CiCaller caller, String projectId, @Nullable String milestoneId,
            List<String> milestoneIds, @Nullable String runId, WriteResult.TestResultsResult.@Nullable Upload staged) {
        // a command with an upload always answers its file (a new staged file, or the one of the same upload sent again)
        WriteResult.TestResultsResult.Upload file = Objects.requireNonNull(staged, "the staged upload");
        TestIngestTickets issuer = tickets.getIfAvailable();
        boolean open = issuer != null && Objects.equals(file.state(), TestIngestState.STAGED.name())
                && file.stagedUntil() != null && file.stagedUntil().isAfter(clock.instant());
        String ticketVal = null;
        Instant expiresAt = null;
        String transferUrl = null;
        Integer chunkBytes = null;
        if (open) {
            TestIngestTickets.Ticket ticket = issuer.issue(caller.authorId().value(), file.ingestId(), file.size(),
                    file.sha256(), file.stagedUntil(), caller.credentialId());
            ticketVal = ticket.value();
            expiresAt = ticket.expiresAt();
            AttachmentTransferProperties props = transfer.getIfAvailable();
            transferUrl = props == null ? null : props.url();
            chunkBytes = AttachmentProperties.CHUNK_BYTES;
        }
        return new IngestResponse(file.ingestId(), runId, projectId, milestoneId, List.copyOf(milestoneIds),
                file.state(), file.size(), file.received(), file.sha256(), file.format(), ticketVal, expiresAt,
                transferUrl, chunkBytes);
    }
}
