// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.application.tests.ingest.IngestFormatException;
import org.veridger.application.tests.ingest.IngestProblem;
import org.veridger.application.tests.ingest.JUnitXmlReader;
import org.veridger.application.tests.ingest.TestFileInput;
import org.veridger.application.tests.ingest.TestFileSyntax;
import org.veridger.application.tests.ingest.TestNdjsonReader;
import org.veridger.application.tests.ingest.TestRecord;
import org.veridger.application.tests.ingest.XmlCaseMerger;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOptions;
import org.veridger.cli.CliOutput;
import org.veridger.cli.CliPaths;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.UsageException;
import org.veridger.cli.attachment.CiUploadClient;
import org.veridger.cli.attachment.PreparedFile;
import org.veridger.cli.attachment.TestUploadClient;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.files.PrivateTemp;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends a file of test results to the server over HTTP, either in two-step MCP staging mode ({@code plan} / {@code send})
 * or in direct CI mode ({@code --ci}) authenticated by {@code VERIDGER_CI_TOKEN} or vendor-neutral OIDC exchange
 * ({@code --oidc} via {@code VERIDGER_OIDC_TOKEN} or {@code --oidc-token-file}), with the caller's
 * {@code --operation-key} of the run (see {@link CiUploadClient#operationKey(String)}).
 */
@Component
public class TestsUploadCommand implements Command {

    private static final Logger LOG = LoggerFactory.getLogger(TestsUploadCommand.class);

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
    private final CliOutput output;
    private final CliMessages messages;

    TestsUploadCommand(TestUploadClient client, CiUploadClient ciClient, JsonMapper json, CliOutput output,
            CliMessages messages) {
        this.client = client;
        this.ciClient = ciClient;
        this.json = json;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.TESTS_UPLOAD;
    }

    @Override
    public Set<String> options() {
        return Set.of(OUT, STAGING, URL, CI, PROJECT, MILESTONE, MILESTONE_ID, RUN_KEY, ENVIRONMENT, OIDC,
                OIDC_TOKEN_FILE, SYNC, OPERATION_KEY);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (CliOptions.flag(arguments, CI)) {
            runCi(operands, arguments);
            return;
        }
        reject(arguments, PROJECT, MILESTONE, MILESTONE_ID, RUN_KEY, ENVIRONMENT, OIDC, OIDC_TOKEN_FILE, SYNC,
                OPERATION_KEY);
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        String mode = operands.getFirst();
        List<String> files = operands.subList(1, operands.size());
        if ("plan".equals(mode)) {
            reject(arguments, STAGING, URL);
            output.info(json.writeValueAsString(plan(files, CliOptions.valueOrNull(arguments, OUT))));
        } else if ("send".equals(mode)) {
            reject(arguments, OUT);
            if (files.isEmpty()) {
                throw new UsageException(ErrorCode.MISSING_ARGUMENT);
            }
            if (files.size() > 1) {
                throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
            }
            TestUploadClient.Staging staging = TestStagingFile.read(CliOptions.required(arguments, STAGING), json);
            Path file = CliPaths.input(files.getFirst(), ErrorCode.TESTS_NO_FILES);
            output.info(json.writeValueAsString(client.send(file, staging, CliOptions.valueOrNull(arguments, URL))));
        } else {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
    }

    private void runCi(List<String> operands, ApplicationArguments arguments) {
        reject(arguments, STAGING);
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        String projectId = CliOptions.required(arguments, PROJECT);
        String milestone = CliOptions.valueOrNull(arguments, MILESTONE);
        String milestoneId = CliOptions.valueOrNull(arguments, MILESTONE_ID);
        if (milestone != null && milestoneId != null) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        boolean oidc = CliOptions.flag(arguments, OIDC);
        String oidcTokenFileText = CliOptions.valueOrNull(arguments, OIDC_TOKEN_FILE);
        if (oidcTokenFileText != null && !oidc) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        Path oidcTokenFile = oidcTokenFileText == null ? null : TestsScanCommand.checkedOidcTokenFile(oidcTokenFileText);
        boolean sync = CliOptions.flag(arguments, SYNC);
        String runKey = CliOptions.valueOrNull(arguments, RUN_KEY);
        String environment = CliOptions.valueOrNull(arguments, ENVIRONMENT);
        String out = CliOptions.valueOrNull(arguments, OUT);
        String url = CliOptions.valueOrNull(arguments, URL);
        ciClient.validateUrl(url);
        String operationKey = CiUploadClient.operationKey(CliOptions.required(arguments, OPERATION_KEY));

        if (sync) {
            if (operands.size() > 1) {
                throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
            }
            if (runKey != null || environment != null || out != null) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
            Path manifest = CliPaths.input(operands.getFirst(), ErrorCode.TESTS_NO_FILES);
            checkManifest(manifest);
            String response = ciClient.upload(new CiUploadClient.Request(manifest,
                    TestIngestFormat.MANIFEST_NDJSON.name(), projectId, milestone, milestoneId, null, null, true, oidc,
                    oidcTokenFile, url, operationKey));
            output.info(response);
            return;
        }

        List<Path> files = TestFileSet.expand(operands);
        Path tempDir = null;
        Path tempMerged = null;
        try {
            Plan prepared;
            if (files.size() == 1 && out == null) {
                prepared = checked(files.getFirst());
            } else if (out != null) {
                prepared = mergeTo(files, TestsConvertCommand.target(out));
            } else {
                tempDir = PrivateTemp.directory("veridger-ci-");
                tempMerged = tempDir.resolve("results.ndjson");
                prepared = mergeTo(files, tempMerged);
            }
            String response = ciClient.upload(new CiUploadClient.Request(Path.of(prepared.file()), prepared.format(),
                    projectId, milestone, milestoneId, runKey, environment, false, oidc, oidcTokenFile, url, operationKey));
            output.info(response);
        } catch (IOException io) {
            // only the private temporary folder throws here: a file merged into --out reports its own failure
            throw new FailureException(ErrorCode.TESTS_OUT_FAILED, io, "temp", io.getClass().getSimpleName());
        } finally {
            deleteQuietly(tempMerged);
            deleteQuietly(tempDir);
        }
    }

    /** One file is checked as it is; several, or any with {@code --out}, are merged into one file of results at {@code --out}. */
    private Plan plan(List<String> operands, String out) {
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        List<Path> files = TestFileSet.expand(operands);
        if (files.size() == 1 && out == null) {
            return checked(files.getFirst());
        }
        if (out == null) {
            throw new UsageException(ErrorCode.TESTS_OUT_INVALID, "--out");
        }
        return mergeTo(files, TestsConvertCommand.target(out));
    }

    private Plan mergeTo(List<Path> files, Path target) {
        XmlCaseMerger merger = new XmlCaseMerger();
        for (Path file : files) {
            TestsConvertCommand.read(file, merger, messages);
        }
        if (merger.size() == 0) {
            throw refused(files.getFirst(), IngestProblem.NO_RESULTS, 0);
        }
        TestsConvertCommand.write(target, merger.results());
        return plan(target, TestIngestFormat.TEST_NDJSON, merger.size());
    }

    /** Reads the whole file as the server will, so a file the server would refuse is refused here first. */
    private Plan checked(Path file) {
        int[] results = {0};
        TestIngestFormat format;
        try (InputStream raw = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS);
                TestFileInput.Opened opened = TestFileInput.open(raw, Files.size(file))) {
            if (opened.syntax() == TestFileSyntax.JUNIT_XML) {
                format = TestIngestFormat.JUNIT_XML;
                XmlCaseMerger merger = new XmlCaseMerger();
                JUnitXmlReader.read(opened.content(), merger::add);
                results[0] = merger.size();
            } else {
                format = TestIngestFormat.TEST_NDJSON;
                TestNdjsonReader.read(opened.content(), found -> {
                    if (found instanceof TestRecord.CaseLine line) {
                        throw new IngestFormatException(IngestProblem.NOT_RESULTS, line.line());
                    }
                    if (found instanceof TestRecord.ResultLine) {
                        results[0]++;
                    }
                });
            }
        } catch (IngestFormatException refused) {
            throw refused(file, refused.problem(), refused.line(), refused);
        } catch (IOException unreadable) {
            throw refused(file, IngestProblem.UNREADABLE, 0, unreadable);
        }
        if (results[0] == 0) {
            throw refused(file, IngestProblem.NO_RESULTS, 0);
        }
        return plan(file, format, results[0]);
    }

    private void checkManifest(Path file) {
        int[] cases = {0};
        try (InputStream raw = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS);
                TestFileInput.Opened opened = TestFileInput.open(raw, Files.size(file))) {
            if (opened.syntax() != TestFileSyntax.NDJSON) {
                throw new IngestFormatException(IngestProblem.WRONG_FORMAT, 1);
            }
            TestNdjsonReader.read(opened.content(), found -> {
                if (found instanceof TestRecord.ResultLine line) {
                    throw new IngestFormatException(IngestProblem.NOT_MANIFEST, line.line());
                }
                if (found instanceof TestRecord.CaseLine) {
                    cases[0]++;
                }
            });
        } catch (IngestFormatException refused) {
            throw refused(file, refused.problem(), refused.line(), refused);
        } catch (IOException unreadable) {
            throw refused(file, IngestProblem.UNREADABLE, 0, unreadable);
        }
        if (cases[0] == 0) {
            throw refused(file, IngestProblem.NO_CASES, 0);
        }
    }

    private FailureException refused(Path file, IngestProblem problem, long line) {
        return refused(file, problem, line, null);
    }

    private FailureException refused(Path file, IngestProblem problem, long line, Throwable cause) {
        return new FailureException(ErrorCode.TESTS_FILE_INVALID, cause, file.toString(),
                messages.get("tests.problem." + problem.name()), Long.toString(line));
    }

    private static Plan plan(Path file, TestIngestFormat format, int results) {
        PreparedFile.Measure measure = PreparedFile.measure(file);
        return new Plan(file.toString(), measure.size(), measure.sha256(), format.name(), results);
    }

    private static void reject(ApplicationArguments arguments, String... options) {
        for (String option : options) {
            if (arguments.containsOption(option)) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
        }
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException cleanupFailure) {
            LOG.warn("could not remove temporary file {}", path, cleanupFailure);
        }
    }

    /** What {@code plan} prints: the file to send and the three values of the {@code upload} argument, and its results. */
    record Plan(String file, long size, String sha256, String format, int results) {
    }
}
