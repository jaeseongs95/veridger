// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.attachment;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentRekey;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;

/**
 * {@code attachments-rekey --from=<keyId>} (common design 4.3): writes every current file that was written with the key
 * {@code <keyId>} again under the active key ({@link AttachmentRekey}) and says how many files were written and how many were
 * skipped because another run had replaced them meanwhile. The key that is named has to differ from the active key. The old
 * files become replaced files: {@code attachments-check} moves them under {@code orphans/} once {@code orphan-grace} has passed
 * since the new row, which the message tells the owner. The key itself is never printed.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class AttachmentsRekeyCommand implements LedgerCommand {

    static final String FROM = "from";

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<AttachmentRekey> rekey;
    private final ObjectProvider<AttachmentProperties> properties;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.ATTACHMENTS_REKEY;
    }

    @Override
    public Set<String> options() {
        return Set.of(FROM);
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String from = CliOptions.required(context, FROM);
        CliLedger target = DatabaseBeans.require(ledger);
        AttachmentRekey attachments = AttachmentBeans.require(rekey);
        String active = AttachmentBeans.require(properties).activeKeyId();
        if (active == null) {
            // no key is active yet (setup has not made the first one): there is no key to write the files under
            throw new UsageException(ServerErrorCode.ATTACHMENTS_NOT_CONFIGURED);
        }
        if (Objects.equals(from, active)) {
            throw new UsageException(ServerErrorCode.ATTACHMENTS_REKEY_FROM_ACTIVE, from);
        }
        AttachmentRekey.Result result = target.call(() -> attachments.rekey(target.actor(), from));
        output.info(messages.get("attachments-rekey.done", String.valueOf(result.rewritten()), from, active,
                String.valueOf(result.skipped())));
    }
}
