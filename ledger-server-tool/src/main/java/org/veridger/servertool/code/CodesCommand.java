// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.code;

import java.util.List;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.ListedCode;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;

/**
 * {@code codes [<group>]}: lists the common codes of one group, or of every group, one line each: group, code, state, sort
 * order and the names in both languages (the texts as stored); a relation kind adds its direction (GIVEN or CANONICAL).
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class CodesCommand implements LedgerCommand {

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<CommonCodeService> codes;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.CODES;
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (operands.size() > 1) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        CliLedger target = DatabaseBeans.require(ledger);
        for (ListedCode listed : target.call(() -> DatabaseBeans.require(codes).listed(operands.isEmpty() ? null : operands.getFirst()))) {
            CommonCode code = listed.code();
            // a relation kind also says how a relation of it keeps its two ends; the other groups have no direction
            String key = code.group() == CodeGroup.RELATION_KIND ? "codes.line.relation" : "codes.line";
            output.info(messages.get(key, code.group().name(), code.code().value(), code.state().name(),
                    String.valueOf(code.sortOrder()), code.nameKo(), code.nameEn(), code.direction().name()));
        }
    }
}
