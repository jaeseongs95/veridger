// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.adapter.junit5.VeridgerRunParts;
import org.veridger.client.ClientCommand;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.UsageException;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code tests-join --parts=<folder>... [--manifest-out=<file>] [--results-out=<file>]}: joins the part files that the test JVMs of
 * a build wrote into the list of the tests and the results ({@link VeridgerRunParts}). Only the newest run of the parts folders is
 * joined; the older runs that are left out are named in what the command prints. An earlier file at an output is replaced, and a
 * join that is refused fails the command.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class TestsJoinCommand implements LedgerCommand {

    static final String PARTS = "parts";
    static final String MANIFEST_OUT = "manifest-out";
    static final String RESULTS_OUT = "results-out";
    /** The tool that the joined files name: the one whose parts they are. */
    private static final String TOOL = "veridger-gradle-adapter";

    private final JsonMapper json;

    @Override
    public ClientCommand name() {
        return ClientCommand.TESTS_JOIN;
    }

    @Override
    public Set<String> options() {
        return Set.of(PARTS, MANIFEST_OUT, RESULTS_OUT);
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        List<Path> roots = roots(context, call);
        Path manifestOut = output(context, call, MANIFEST_OUT);
        Path resultsOut = output(context, call, RESULTS_OUT);
        if (manifestOut == null && resultsOut == null) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        try {
            // signature from VeridgerRunParts.join
            var joined = VeridgerRunParts.join(roots, manifestOut, resultsOut, TOOL);
            call.output().info(json.writeValueAsString(new Summary(joined.runId(),
                    manifestOut == null ? null : joined.tests(), resultsOut == null ? null : joined.results(),
                    joined.leftOut().stream().map(String::valueOf).toList(),
                    manifestOut == null ? null : manifestOut.toString(), resultsOut == null ? null : resultsOut.toString())));
        } catch (IOException | IllegalArgumentException | IllegalStateException refused) {
            throw new FailureException(ClientErrorCode.TESTS_JOIN_FAILED, refused, String.valueOf(refused.getMessage()));
        }
    }

    /** The folders of {@code --parts}, which may be given several times. */
    private static List<Path> roots(CommandContext context, CommandCall call) {
        List<String> values = CliOptions.values(context, PARTS);
        if (values == null) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        if (values.isEmpty() || values.stream().anyMatch(String::isBlank)) {
            throw new UsageException(ErrorCode.MISSING_OPTION_VALUE);
        }
        return values.stream().map(value -> call.path(value, ClientErrorCode.TESTS_NO_FILES)).toList();
    }

    private static @Nullable Path output(CommandContext context, CommandCall call, String option) {
        String value = CliOptions.valueOrNull(context, option);
        return value == null ? null : call.path(value, ErrorCode.TESTS_OUT_INVALID);
    }

    /**
     * What the command prints: the run that was joined, how many tests and results were written, the folders whose parts of older
     * runs were left out, and the files written.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Summary(@Nullable String runId, @Nullable Integer tests, @Nullable Integer results, List<String> leftOut,
            @Nullable String manifestOut, @Nullable String resultsOut) {
    }
}
