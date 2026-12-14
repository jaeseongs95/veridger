// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import java.util.List;
import java.util.Set;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliOptions;
import org.veridger.cli.CliOutput;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.cli.attachment.TestUploadClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * Prints where the transfer of a staged file of test results stands on the server: its state ({@code STAGED} while it waits for
 * bytes or to be published, then {@code PARSED} or {@code FAILED}), the bytes the server holds and the next chunk it expects.
 */
@Component
public class TestsStatusCommand implements Command {

    private final TestUploadClient client;
    private final JsonMapper json;
    private final CliOutput output;

    TestsStatusCommand(TestUploadClient client, JsonMapper json, CliOutput output) {
        this.client = client;
        this.json = json;
        this.output = output;
    }

    @Override
    public CliCommand name() {
        return CliCommand.TESTS_STATUS;
    }

    @Override
    public Set<String> options() {
        return Set.of(TestsUploadCommand.STAGING, TestsUploadCommand.URL);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        TestUploadClient.Staging staging = TestStagingFile.read(CliOptions.required(arguments, TestsUploadCommand.STAGING),
                json);
        output.info(json.writeValueAsString(client.progress(staging, CliOptions.valueOrNull(arguments, TestsUploadCommand.URL))));
    }
}
