// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.ci;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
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
            @JsonProperty("project_id") String projectId,
            @JsonProperty("milestone_id") String milestoneId,
            @JsonProperty("milestone") String milestone,
            @JsonProperty("milestone_ids") List<String> milestoneIds,
            @JsonProperty("milestones") List<String> milestones,
            @JsonProperty("unlink_missing") Boolean unlinkMissing,
            @JsonProperty("kind") String kind,
            @JsonProperty("run_key") String runKey,
            @JsonProperty("environment") String environment,
            @JsonProperty("format") String format,
            @JsonProperty("size") Long size,
            @JsonProperty("sha256") String sha256,
            @JsonProperty("operation_key") String operationKey,
            @JsonProperty("reason") String reason) {
    }

    public record IngestResponse(
            @JsonProperty("ingest_id") String ingestId,
            @JsonProperty("run_id") String runId,
            @JsonProperty("project_id") String projectId,
            @JsonProperty("milestone_id") String milestoneId,
            @JsonProperty("milestone_ids") List<String> milestoneIds,
            @JsonProperty("state") String state,
            @JsonProperty("size") long size,
            @JsonProperty("received_bytes") long receivedBytes,
            @JsonProperty("sha256") String sha256,
            @JsonProperty("format") String format,
            @JsonProperty("upload_ticket") String uploadTicket,
            @JsonProperty("expires_at") Instant expiresAt,
            @JsonProperty("transfer_url") String transferUrl,
            @JsonProperty("chunk_bytes") Integer chunkBytes) {
    }

    public record ResultItem(
            @JsonProperty("case_id") String caseId,
            @JsonProperty("test_ref") String testRef,
            @JsonProperty("outcome") String outcome,
            @JsonProperty("flaky") Boolean flaky,
            @JsonProperty("attempts") Integer attempts,
            @JsonProperty("duration_ms") Long durationMs,
            @JsonProperty("message") String message) {
    }

    public record ResultsRequest(
            @JsonProperty("project_id") String projectId,
            @JsonProperty("milestone_id") String milestoneId,
            @JsonProperty("milestone") String milestone,
            @JsonProperty("run_key") String runKey,
            @JsonProperty("environment") String environment,
            @JsonProperty("ingest_id") String ingestId,
            @JsonProperty("results") List<ResultItem> results,
            @JsonProperty("operation_key") String operationKey,
            @JsonProperty("reason") String reason) {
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
            @JsonProperty("kind") String kind,
            @JsonProperty("test_ref") String testRef,
            @JsonProperty("title") String title,
            @JsonProperty("purpose") String purpose,
            @JsonProperty("preconditions") String preconditions,
            @JsonProperty("steps") String steps,
            @JsonProperty("expected_result") String expectedResult,
            @JsonProperty("priority") String priority,
            @JsonProperty("framework") String framework,
            @JsonProperty("path") String path,
            @JsonProperty("tags") List<String> tags,
            @JsonProperty("disabled") Boolean disabled) {
    }

    public record RenameItem(
            @JsonProperty("from") String from,
            @JsonProperty("to") String to) {
    }

    public record SyncRequest(
            @JsonProperty("project_id") String projectId,
            @JsonProperty("milestone_id") String milestoneId,
            @JsonProperty("milestone") String milestone,
            @JsonProperty("milestone_ids") List<String> milestoneIds,
            @JsonProperty("milestones") List<String> milestones,
            @JsonProperty("unlink_missing") Boolean unlinkMissing,
            @JsonProperty("ingest_id") String ingestId,
            @JsonProperty("source_ref") String sourceRef,
            @JsonProperty("cases") List<CaseItem> cases,
            @JsonProperty("renames") List<RenameItem> renames,
            @JsonProperty("operation_key") String operationKey,
            @JsonProperty("reason") String reason) {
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
            @RequestBody IngestRequest req) {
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
                refuseForResults("milestone_ids", req.milestoneIds() != null && !req.milestoneIds().isEmpty());
                refuseForResults("milestones", req.milestones() != null && !req.milestones().isEmpty());
                refuseForResults("unlink_missing", req.unlinkMissing() != null);
                TestResultsCommand cmd = new TestResultsCommand(opKey, projectId, req.milestoneId(), req.milestone(),
                        req.runKey(), req.environment(), null, upload, null, reason);
                WriteResult.TestResultsResult staged = syncService.resultsAsCi(caller, cmd);
                yield ResponseEntity.ok()
                        .header(HttpHeaders.CACHE_CONTROL, "no-store")
                        .body(toIngestResponse(caller, staged.projectId(), staged.milestoneId(),
                                staged.milestoneId() == null ? List.of() : List.of(staged.milestoneId()),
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
            @RequestBody ResultsRequest req) {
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
            @RequestBody SyncRequest req) {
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

    private CiCaller requireCaller(String authorization) {
        String bearer = CiOidcExchangeController.extractBearer(authorization);
        return ciAuth.authenticateBearer(bearer)
                .orElseThrow(() -> new TrustException(TrustCode.CI_CREDENTIAL_INVALID, List.of()));
    }

    private static String effectiveProject(CiCaller caller, String requestedProject) {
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
    private static String requireOperationKey(String given) {
        if (given == null) {
            throw ValidationException.invalid(OPERATION_KEY, ValidationReason.REQUIRED);
        }
        return OperationKey.find(given).map(OperationKey::value).orElseThrow(() -> ValidationException.invalid(
                OPERATION_KEY, ValidationReason.MUST_BE_CHARS_RANGE, Integer.toString(OperationKey.MIN_LENGTH),
                Integer.toString(OperationKey.MAX_LENGTH)));
    }

    private static String defaultReason(String given) {
        return given == null || given.isBlank() ? DEFAULT_CI_REASON : given.strip();
    }

    private static List<TestResultsCommand.ResultInput> mapResults(List<ResultItem> raw) {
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

    private static List<TestSyncCommand.CaseInput> mapCases(List<CaseItem> raw) {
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

    private static List<TestSyncCommand.RenameInput> mapRenames(List<RenameItem> raw) {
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

    private IngestResponse toIngestResponse(CiCaller caller, String projectId, String milestoneId,
            List<String> milestoneIds, String runId, WriteResult.TestResultsResult.Upload staged) {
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
