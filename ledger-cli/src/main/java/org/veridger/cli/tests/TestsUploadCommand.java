// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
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
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.UsageException;
import org.veridger.cli.attachment.PreparedFile;
import org.veridger.cli.attachment.TestUploadClient;
import org.veridger.domain.rule.TestIngestFormat;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends a file of test results to the server over HTTP, for runs too large to write inline into {@code ledger_test_results}.
 * {@code plan} checks the file on this machine and prints its size, SHA-256 and format for the {@code upload} argument of
 * {@code ledger_test_results} (several JUnit XML files are first merged into one file of results at {@code --out}); {@code send}
 * sends it with the ticket of the answer of that call ({@code --staging}), resuming from the chunk the server holds.
 */
@Component
public class TestsUploadCommand implements Command {

    static final String OUT = "out";
    static final String STAGING = "staging";
    static final String URL = "url";

    private final TestUploadClient client;
    private final JsonMapper json;
    private final CliOutput output;
    private final CliMessages messages;

    TestsUploadCommand(TestUploadClient client, JsonMapper json, CliOutput output, CliMessages messages) {
        this.client = client;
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
        return Set.of(OUT, STAGING, URL);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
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
            Path file = Path.of(files.getFirst()).toAbsolutePath().normalize();
            output.info(json.writeValueAsString(client.send(file, staging, CliOptions.valueOrNull(arguments, URL))));
        } else {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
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
        Path target = TestsConvertCommand.target(out);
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
            throw refused(file, refused.problem(), refused.line());
        } catch (IOException unreadable) {
            throw refused(file, IngestProblem.UNREADABLE, 0);
        }
        if (results[0] == 0) {
            throw refused(file, IngestProblem.NO_RESULTS, 0);
        }
        return plan(file, format, results[0]);
    }

    private FailureException refused(Path file, IngestProblem problem, long line) {
        return new FailureException(ErrorCode.TESTS_FILE_INVALID, file.toString(),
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

    /** What {@code plan} prints: the file to send and the three values of the {@code upload} argument, and its results. */
    record Plan(String file, long size, String sha256, String format, int results) {
    }
}
