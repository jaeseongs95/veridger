// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.application.tests.ingest.IngestFormatException;
import org.veridger.application.tests.ingest.IngestProblem;
import org.veridger.application.tests.ingest.TestFileSyntax;
import org.veridger.application.tests.ingest.TestNdjsonReader;
import org.veridger.application.tests.ingest.TestRecord;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOptions;
import org.veridger.cli.CliOutput;
import org.veridger.cli.CliPaths;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.UsageException;
import org.veridger.cli.attachment.PreparedFile;
import org.veridger.cli.attachment.TestUploadClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends a test manifest to the server over HTTP, for a plan too large to write inline into {@code ledger_test_sync}.
 * {@code plan} reads the manifest on this machine as the server will and prints its size and SHA-256 for the {@code upload}
 * argument of {@code ledger_test_sync}, and how many cases it holds; {@code send} sends it with the ticket of the answer of that
 * call ({@code --staging}), resuming from the chunk the server holds, and prints the {@code ingest_id} to sync from.
 */
@Component
public class TestsSyncCommand implements Command {

    static final String STAGING = "staging";
    static final String URL = "url";

    private final TestUploadClient client;
    private final JsonMapper json;
    private final CliOutput output;
    private final CliMessages messages;

    TestsSyncCommand(TestUploadClient client, JsonMapper json, CliOutput output, CliMessages messages) {
        this.client = client;
        this.json = json;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.TESTS_SYNC;
    }

    @Override
    public Set<String> options() {
        return Set.of(STAGING, URL);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (operands.isEmpty() || operands.size() == 1) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        if (operands.size() > 2) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String mode = operands.getFirst();
        Path file = CliPaths.input(operands.get(1), ErrorCode.INVALID_OPTION_VALUE);
        if ("plan".equals(mode)) {
            if (arguments.containsOption(STAGING) || arguments.containsOption(URL)) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
            output.info(json.writeValueAsString(plan(file)));
        } else if ("send".equals(mode)) {
            TestUploadClient.Staging staging = TestStagingFile.read(CliOptions.required(arguments, STAGING), json);
            output.info(json.writeValueAsString(client.send(file, staging, CliOptions.valueOrNull(arguments, URL))));
        } else {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
    }

    /** Reads the whole manifest as the server will, so a manifest the server would refuse is refused here first. */
    private Plan plan(Path file) {
        int cases = countManifestCases(file, messages);
        PreparedFile.Measure measure = PreparedFile.measure(file);
        return new Plan(file.toString(), measure.size(), measure.sha256(), cases);
    }

    /** Reads the whole manifest as the server will, so a manifest the server would refuse is refused here first. */
    static int countManifestCases(Path file, CliMessages messages) {
        int[] cases = {0};
        try {
            TestFileSet.readPlain(file, opened -> {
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
            });
        } catch (IngestFormatException refused) {
            throw refused(file, messages, refused.problem(), refused.line(), refused);
        } catch (IOException unreadable) {
            throw refused(file, messages, IngestProblem.UNREADABLE, 0, unreadable);
        }
        if (cases[0] == 0) {
            throw refused(file, messages, IngestProblem.NO_CASES, 0, null);
        }
        return cases[0];
    }

    private static FailureException refused(Path file, CliMessages messages, IngestProblem problem, long line,
            @Nullable Throwable cause) {
        return new FailureException(ErrorCode.TESTS_FILE_INVALID, cause, file.toString(),
                messages.get(TestsConvertCommand.problemKey(problem)), Long.toString(line));
    }

    /** What {@code plan} prints: the file to send, the two values of the {@code upload} argument, and its cases. */
    record Plan(String file, long size, String sha256, int cases) {
    }
}
