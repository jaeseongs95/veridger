// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.client.ClientCommand;
import org.veridger.client.ClientErrorCode;
import org.veridger.client.attachment.PreparedFile;
import org.veridger.client.attachment.TestUploadClient;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.UsageException;
import org.veridger.testformat.IngestFormatException;
import org.veridger.testformat.IngestProblem;
import org.veridger.testformat.TestFileSyntax;
import org.veridger.testformat.TestNdjsonReader;
import org.veridger.testformat.TestRecord;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends a test manifest to the server over HTTP, for a plan too large to write inline into {@code ledger_test_sync}.
 * {@code plan} reads the manifest on this machine as the server will and prints its size and SHA-256 for the {@code upload}
 * argument of {@code ledger_test_sync}, the suite it is for, and how many tests, test case numbers and tests without a number it
 * holds; {@code send} sends it with the ticket of the answer of that call ({@code --staging}), resuming from the chunk the server
 * holds, and prints the {@code ingest_id} to sync from.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class TestsSyncCommand implements LedgerCommand {

    static final String STAGING = "staging";
    static final String URL = "url";

    private final TestUploadClient client;
    private final JsonMapper json;

    @Override
    public ClientCommand name() {
        return ClientCommand.TESTS_SYNC;
    }

    @Override
    public Set<String> options() {
        return Set.of(STAGING, URL);
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (operands.isEmpty() || operands.size() == 1) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        if (operands.size() > 2) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String mode = operands.getFirst();
        Path file = call.input(operands.get(1), ErrorCode.INVALID_OPTION_VALUE);
        if ("plan".equals(mode)) {
            if (CliOptions.given(context, STAGING) || CliOptions.given(context, URL)) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
            call.output().info(json.writeValueAsString(plan(file, call.messages())));
        } else if ("send".equals(mode)) {
            TestUploadClient.Staging staging = TestStagingFile.read(call, CliOptions.required(context, STAGING), json);
            call.output().info(json.writeValueAsString(client.send(file, staging, CliOptions.valueOrNull(context, URL))));
        } else {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
    }

    /** Reads the whole manifest as the server will, so a manifest the server would refuse is refused here first. */
    private Plan plan(Path file, CliMessages messages) {
        ManifestCounts counts = readManifest(file, messages);
        PreparedFile.Measure measure = PreparedFile.measure(file);
        return new Plan(file.toString(), measure.size(), measure.sha256(), counts.suite, counts.tests, counts.cases,
                counts.unnumbered);
    }

    /** The suite of a manifest, and how many tests, numbers on them and tests without a number it holds. */
    static final class ManifestCounts {

        private String suite = "";
        private int tests;
        private int cases;
        private int unnumbered;

        private void add(TestRecord found) {
            switch (found) {
                case TestRecord.Header header -> suite = header.suite();
                case TestRecord.TestLine test -> {
                    tests++;
                    cases += test.caseIds().size();
                    unnumbered += test.caseIds().isEmpty() ? 1 : 0;
                }
                case TestRecord.CoverageLine line -> throw new IngestFormatException(IngestProblem.NOT_MANIFEST, line.line());
                case TestRecord.ResultLine line -> throw new IngestFormatException(IngestProblem.NOT_MANIFEST, line.line());
            }
        }
    }

    /** Reads the whole manifest as the server will, so a manifest the server would refuse is refused here first. */
    static ManifestCounts readManifest(Path file, CliMessages messages) {
        ManifestCounts counts = new ManifestCounts();
        try {
            TestFileSet.readPlain(file, opened -> {
                if (opened.syntax() != TestFileSyntax.NDJSON) {
                    throw new IngestFormatException(IngestProblem.WRONG_FORMAT, 1);
                }
                TestNdjsonReader.read(opened.content(), counts::add);
            });
        } catch (IngestFormatException refused) {
            throw refused(file, messages, refused.problem(), refused.line(), refused);
        } catch (IOException unreadable) {
            throw refused(file, messages, IngestProblem.UNREADABLE, 0, unreadable);
        }
        if (counts.tests == 0) {
            throw refused(file, messages, IngestProblem.NO_CASES, 0, null);
        }
        return counts;
    }

    private static FailureException refused(Path file, CliMessages messages, IngestProblem problem, long line,
            @Nullable Throwable cause) {
        return new FailureException(ClientErrorCode.TESTS_FILE_INVALID, cause, file.toString(),
                messages.get(TestsConvertCommand.problemKey(problem)), Long.toString(line));
    }

    /** What {@code plan} prints: the file to send, the two values of the {@code upload} argument, and what it holds. */
    record Plan(String file, long size, String sha256, String suite, int tests, int cases, int unnumbered) {
    }
}
