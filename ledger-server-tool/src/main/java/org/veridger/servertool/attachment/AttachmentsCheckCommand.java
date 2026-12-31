// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.attachment;

import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.application.attachment.AttachmentCheck;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.UsageException;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;

/**
 * {@code attachments-check [--purge-orphans]} (common design 7): reconciles the attachment folder, the key files and the
 * database through {@link AttachmentCheck}. A file that no row names and that is older than {@code orphan-grace} and a file that
 * a re-encryption replaced are moved under {@code orphans/} (never deleted); a quarantined file whose row exists again (after a
 * restore) is moved back. The report gives the counts and the ids of the attachments that are missing, damaged or referenced by
 * no history row, and never a storage key or a path. The exit code is 0 when no attachment is missing or damaged, and 1
 * (ATTACHMENTS_NOT_CLEAN) otherwise. {@code --purge-orphans} first empties {@code orphans/} and records the count in the
 * owner's audit trail; nothing else deletes a file, and there is no option that removes the files of the check.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class AttachmentsCheckCommand implements LedgerCommand {

    static final String PURGE_ORPHANS = "purge-orphans";

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<AttachmentCheck> check;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.ATTACHMENTS_CHECK;
    }

    @Override
    public Set<String> options() {
        return Set.of(PURGE_ORPHANS);
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        boolean purge = CliOptions.flag(context, PURGE_ORPHANS);
        CliLedger target = DatabaseBeans.require(ledger);
        AttachmentCheck attachments = AttachmentBeans.require(check);
        if (purge) {
            int deleted = target.call(() -> attachments.purgeQuarantine(target.actor()));
            output.info(messages.get("attachments-check.purged", String.valueOf(deleted)));
        }
        AttachmentCheck.Report report = target.call(() -> attachments.run(true));
        output.info(messages.get("attachments-check.summary", String.valueOf(report.attachments()),
                String.valueOf(report.missing().size()), String.valueOf(report.damaged().size()),
                String.valueOf(report.unreferenced().size())));
        output.info(messages.get("attachments-check.files", String.valueOf(report.orphansQuarantined()),
                String.valueOf(report.orphansWaiting()), String.valueOf(report.replacedQuarantined()),
                String.valueOf(report.restored()), String.valueOf(report.quarantined())));
        for (String id : report.missing()) {
            output.info(messages.get("attachments-check.missing", id));
        }
        for (String id : report.damaged()) {
            output.info(messages.get("attachments-check.damaged", id));
        }
        for (String id : report.unreferenced()) {
            output.info(messages.get("attachments-check.unreferenced", id));
        }
        if (!report.clean()) {
            throw new FailureException(ServerErrorCode.ATTACHMENTS_NOT_CLEAN, String.valueOf(report.missing().size()),
                    String.valueOf(report.damaged().size()));
        }
    }
}
