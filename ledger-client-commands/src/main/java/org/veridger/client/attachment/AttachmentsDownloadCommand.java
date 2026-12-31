// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.client.ClientCommand;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliPaths;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Transfers a verified attachment to a caller-chosen file without putting its body on stdout. The signed ticket of the
 * plan ({@code artifact_read}) is the only credential: the file comes from {@code GET /attachments/download} of the server
 * with that ticket in a header, with no MCP connection, no bearer token and no browser sign-in. The server is {@code --url}, else the
 * {@code transferUrl} of the plan (the address the server gave, held to the rules of {@code --url}), else the local server. The size
 * and the SHA-256 of the plan are checked before the file appears at its path.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class AttachmentsDownloadCommand implements LedgerCommand {

    private static final String PLAN = "plan";
    private static final String OUT = "out";
    private static final String URL = "url";
    /** The most a plan (the data of {@code artifact_read}) may hold: a few short fields. */
    private static final int MAX_PLAN_BYTES = 65_536;

    private final DownloadClient downloads;
    private final JsonMapper json;

    @Override
    public ClientCommand name() {
        return ClientCommand.ATTACHMENTS_DOWNLOAD;
    }

    @Override
    public Set<String> options() {
        return Set.of(PLAN, OUT, URL);
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        Path planPath = AttachmentsPrepareCommand.parsePath(call, CliOptions.required(context, PLAN));
        Path target = AttachmentsPrepareCommand.parsePath(call, CliOptions.required(context, OUT));
        DownloadClient.requireFree(target);
        DownloadPlan plan = readPlan(planPath, CommandCall.shown(CliOptions.required(context, PLAN)));
        downloads.save(plan, target, CliOptions.valueOrNull(context, URL));
        call.output().info(json.writeValueAsString(new Saved(target.toString(), plan.size(), plan.sha256())));
    }

    private DownloadPlan readPlan(Path path, String shown) {
        try {
            return DownloadPlan.read(json, CliPaths.readText(path, MAX_PLAN_BYTES));
        } catch (CharacterCodingException badEncoding) {
            throw invalid(shown, "file is not valid UTF-8", badEncoding);
        } catch (IOException | JacksonException invalid) {
            throw invalid(shown, "expected the artifact_read data object", invalid);
        } catch (IllegalArgumentException incomplete) {
            throw invalid(shown, "expected a valid artifact_read plan", incomplete);
        }
    }

    private static UsageException invalid(String shown, String reason, Throwable cause) {
        return new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, cause, shown, reason);
    }

    private record Saved(String path, long size, String sha256) {
    }
}
