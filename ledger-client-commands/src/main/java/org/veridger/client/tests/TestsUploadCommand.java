// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import java.util.function.Supplier;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.client.ClientCommand;
import org.veridger.client.ClientErrorCode;
import org.veridger.client.attachment.CiUploadClient;
import org.veridger.client.attachment.PreparedFile;
import org.veridger.client.attachment.TestUploadClient;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.NewTarget;
import org.veridger.commandline.UsageException;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PrivateTemp;
import org.veridger.testformat.IngestFormatException;
import org.veridger.testformat.IngestProblem;
import org.veridger.testformat.JUnitXmlReader;
import org.veridger.testformat.TestFileSyntax;
import org.veridger.testformat.TestNdjsonReader;
import org.veridger.testformat.TestRecord;
import org.veridger.testformat.XmlCaseMerger;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends a file of test results to the server over HTTP, either in two-step MCP staging mode ({@code plan} / {@code send})
 * or in direct CI mode ({@code --ci}) authenticated by {@code VERIDGER_CI_TOKEN} or vendor-neutral OIDC exchange
 * ({@code --oidc} via {@code VERIDGER_OIDC_TOKEN} or {@code --oidc-token-file}), with the caller's
 * {@code --operation-key} of the run (see {@link CiUploadClient#operationKey(String)}).
 */
@Component
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class TestsUploadCommand implements LedgerCommand {

    static final String OUT = "out";
    static final String STAGING = "staging";
    static final String URL = "url";
    static final String CI = "ci";
    static final String PROJECT = "project";
    static final String MILESTONE = "milestone";
    static final String MILESTONE_ID = "milestone-id";
    static final String RUN_KEY = "run-key";
    static final String ENVIRONMENT = "environment";
    static final String OIDC = "oidc";
    static final String OIDC_TOKEN_FILE = "oidc-token-file";
    static final String SYNC = "sync";
    static final String OPERATION_KEY = "operation-key";

    private final TestUploadClient client;
    private final CiUploadClient ciClient;
    private final JsonMapper json;
    private final Supplier<XmlCaseMerger> mergers;

    @Override
    public ClientCommand name() {
        return ClientCommand.TESTS_UPLOAD;
    }

    @Override
    public Set<String> options() {
        return Set.of(OUT, STAGING, URL, CI, PROJECT, MILESTONE, MILESTONE_ID, RUN_KEY, ENVIRONMENT, OIDC,
                OIDC_TOKEN_FILE, SYNC, OPERATION_KEY);
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (CliOptions.flag(context, CI)) {
            runCi(operands, context, call);
            return;
        }
        reject(context, PROJECT, MILESTONE, MILESTONE_ID, RUN_KEY, ENVIRONMENT, OIDC, OIDC_TOKEN_FILE, SYNC,
                OPERATION_KEY);
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        String mode = operands.getFirst();
        List<String> files = operands.subList(1, operands.size());
        if ("plan".equals(mode)) {
            reject(context, STAGING, URL);
            call.output().info(json.writeValueAsString(plan(call, files, CliOptions.valueOrNull(context, OUT))));
        } else if ("send".equals(mode)) {
            reject(context, OUT);
            if (files.isEmpty()) {
                throw new UsageException(ErrorCode.MISSING_ARGUMENT);
            }
            if (files.size() > 1) {
                throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
            }
            TestUploadClient.Staging staging = TestStagingFile.read(call, CliOptions.required(context, STAGING), json);
            Path file = call.input(files.getFirst(), ClientErrorCode.TESTS_NO_FILES);
            call.output().info(json.writeValueAsString(client.send(file, staging, CliOptions.valueOrNull(context, URL))));
        } else {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
    }

    private void runCi(List<String> operands, CommandContext context, CommandCall call) {
        reject(context, STAGING);
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        String projectId = CliOptions.required(context, PROJECT);
        String milestone = CliOptions.valueOrNull(context, MILESTONE);
        String milestoneId = CliOptions.valueOrNull(context, MILESTONE_ID);
        if (milestone != null && milestoneId != null) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        boolean oidc = CliOptions.flag(context, OIDC);
        String oidcTokenFileText = CliOptions.valueOrNull(context, OIDC_TOKEN_FILE);
        if (oidcTokenFileText != null && !oidc) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        Path oidcTokenFile = oidcTokenFileText == null ? null : TestsScanCommand.checkedOidcTokenFile(call, oidcTokenFileText);
        boolean sync = CliOptions.flag(context, SYNC);
        String runKey = CliOptions.valueOrNull(context, RUN_KEY);
        String environment = CliOptions.valueOrNull(context, ENVIRONMENT);
        String out = CliOptions.valueOrNull(context, OUT);
        String url = CliOptions.valueOrNull(context, URL);
        ciClient.validateUrl(url);
        String operationKey = CiUploadClient.operationKey(CliOptions.required(context, OPERATION_KEY));

        if (sync) {
            if (operands.size() > 1) {
                throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
            }
            if (runKey != null || environment != null || out != null) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
            Path manifest = call.input(operands.getFirst(), ClientErrorCode.TESTS_NO_FILES);
            TestsSyncCommand.readManifest(manifest, call.messages());
            String response = ciClient.upload(call, new CiUploadClient.Request(manifest,
                    TestIngestFormat.MANIFEST_NDJSON.name(), projectId, milestone, milestoneId, null, null, true, oidc,
                    oidcTokenFile, url, operationKey));
            call.output().info(response);
            return;
        }

        List<Path> files = TestFileSet.expand(call, operands);
        Path tempDir = null;
        Path tempMerged = null;
        try {
            Plan prepared;
            if (files.size() == 1 && out == null) {
                prepared = checked(call, files.getFirst());
            } else if (out != null) {
                prepared = mergeTo(call, files, NewTarget.checked(call, out));
            } else {
                tempDir = PrivateTemp.directory("veridger-ci-");
                tempMerged = tempDir.resolve("results.ndjson");
                prepared = mergeTo(call, files, tempMerged);
            }
            String response = ciClient.upload(call, new CiUploadClient.Request(Path.of(prepared.file()), prepared.format(),
                    projectId, milestone, milestoneId, runKey, environment, false, oidc, oidcTokenFile, url, operationKey));
            call.output().info(response);
        } catch (IOException io) {
            // only the private temporary folder throws here: a file merged into --out reports its own failure
            throw new FailureException(ErrorCode.TESTS_OUT_FAILED, io, ErrorPhrase.TEMPORARY_FILE.text(),
                        io.getClass().getSimpleName());
        } finally {
            deleteQuietly(tempMerged);
            deleteQuietly(tempDir);
        }
    }

    /** One file is checked as it is; several, or any with {@code --out}, are merged into one file of results at {@code --out}. */
    private Plan plan(CommandCall call, List<String> operands, @Nullable String out) {
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        List<Path> files = TestFileSet.expand(call, operands);
        if (files.size() == 1 && out == null) {
            return checked(call, files.getFirst());
        }
        if (out == null) {
            throw new UsageException(ErrorCode.TESTS_OUT_INVALID, "--out");
        }
        return mergeTo(call, files, NewTarget.checked(call, out));
    }

    private Plan mergeTo(CommandCall call, List<Path> files, Path target) {
        XmlCaseMerger merger = mergers.get();
        for (Path file : files) {
            TestsConvertCommand.read(file, merger, call.messages());
        }
        if (merger.size() == 0) {
            throw refused(call, files.getFirst(), IngestProblem.NO_RESULTS, 0, null);
        }
        TestsConvertCommand.write(target, TestsConvertCommand.DEFAULT_SUITE, null, merger.results());
        return plan(target, TestIngestFormat.TEST_NDJSON, merger.size());
    }

    /** Reads the whole file as the server will, so a file the server would refuse is refused here first. */
    private Plan checked(CommandCall call, Path file) {
        int[] results = {0};
        TestIngestFormat[] format = new TestIngestFormat[1];
        try {
            TestFileSet.readPlain(file, opened -> {
                if (opened.syntax() == TestFileSyntax.JUNIT_XML) {
                    format[0] = TestIngestFormat.JUNIT_XML;
                    XmlCaseMerger merger = mergers.get();
                    merger.startFile();
                    JUnitXmlReader.read(opened.content(), merger::add);
                    results[0] = merger.size();
                } else {
                    format[0] = TestIngestFormat.TEST_NDJSON;
                    TestNdjsonReader.read(opened.content(), found -> {
                        if (found instanceof TestRecord.TestLine line) {
                            throw new IngestFormatException(IngestProblem.NOT_RESULTS, line.line());
                        }
                        if (found instanceof TestRecord.ResultLine) {
                            results[0]++;
                        }
                    });
                }
            });
        } catch (IngestFormatException refused) {
            throw refused(call, file, refused.problem(), refused.line(), refused);
        } catch (IOException unreadable) {
            throw refused(call, file, IngestProblem.UNREADABLE, 0, unreadable);
        }
        if (results[0] == 0) {
            throw refused(call, file, IngestProblem.NO_RESULTS, 0, null);
        }
        return plan(file, format[0], results[0]);
    }

    private static FailureException refused(CommandCall call, Path file, IngestProblem problem, long line, @Nullable Throwable cause) {
        return new FailureException(ClientErrorCode.TESTS_FILE_INVALID, cause, file.toString(),
                call.messages().get(TestsConvertCommand.problemKey(problem)), Long.toString(line));
    }

    private static Plan plan(Path file, TestIngestFormat format, int results) {
        PreparedFile.Measure measure = PreparedFile.measure(file);
        return new Plan(file.toString(), measure.size(), measure.sha256(), format.name(), results);
    }

    private static void reject(CommandContext context, String... options) {
        for (String option : options) {
            if (CliOptions.given(context, option)) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
        }
    }

    private static void deleteQuietly(@Nullable Path path) {
        if (path == null) {
            return;
        }
        try {
            PinnedDirectory.discard(path);
        } catch (IOException cleanupFailure) {
            LOG.warn("could not remove temporary file {}", path, cleanupFailure);
        }
    }

    /** What {@code plan} prints: the file to send and the three values of the {@code upload} argument, and its results. */
    record Plan(String file, long size, String sha256, String format, int results) {
    }
}
