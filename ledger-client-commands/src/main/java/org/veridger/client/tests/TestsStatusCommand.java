// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.client.ClientCommand;
import org.veridger.client.attachment.TestUploadClient;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Prints where the transfer of a staged file of test results stands on the server: its state ({@code STAGED} while it waits for
 * bytes or to be published, then {@code PARSED} or {@code FAILED}), the bytes the server holds and the next chunk it expects.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class TestsStatusCommand implements LedgerCommand {

    private final TestUploadClient client;
    private final JsonMapper json;

    @Override
    public ClientCommand name() {
        return ClientCommand.TESTS_STATUS;
    }

    @Override
    public Set<String> options() {
        return Set.of(TestsUploadCommand.STAGING, TestsUploadCommand.URL);
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        TestUploadClient.Staging staging = TestStagingFile.read(call, CliOptions.required(context, TestsUploadCommand.STAGING),
                json);
        call.output().info(json.writeValueAsString(client.progress(staging, CliOptions.valueOrNull(context, TestsUploadCommand.URL))));
    }
}
