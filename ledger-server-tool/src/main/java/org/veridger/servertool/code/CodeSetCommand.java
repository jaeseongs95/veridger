// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.code;

import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.admin.CommonCodeService.CodeResult;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.domain.rule.CodeAttributeSlot;
import org.veridger.domain.rule.CodeState;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;

/**
 * {@code code-set <group> <code> <name-ko> [<description-ko>] [--name-en=<text>] [--description-en=<text>] [--sort=<n>]
 * [--inactive] [--direction=<direction>]}: adds a common code or updates it through {@code CommonCodeService}, the service
 * the admin web uses. The texts are taken exactly as given (quotes, line breaks, backslashes and text that looks like a
 * placeholder are data). The English texts fall back to the Korean ones; without {@code --sort} an existing code keeps its position and a new one gets
 * the default; the code is ACTIVE unless {@code --inactive} is given. {@code --direction} is for the group RELATION_KIND: GIVEN
 * keeps the two ends of a relation as the caller gave them, CANONICAL (the default of a new code) makes (a, b) and (b, a) one
 * relation; the direction of a kind that has relations cannot change. Setting a code to what it already is changes nothing.
 * A code is never deleted or renamed. The owner's audit trail records {@code cli:<process user>}.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class CodeSetCommand implements LedgerCommand {

    static final String NAME_EN = "name-en";
    static final String DESCRIPTION_EN = "description-en";
    static final String SORT = "sort";
    static final String INACTIVE = "inactive";
    static final String DIRECTION = "direction";

    /** The options of the attribute columns: {@code --atrb01} to {@code --atrb10}. */
    static final List<String> ATTRIBUTES = java.util.stream.IntStream.rangeClosed(1, CodeAttributeSlot.SLOTS)
            .mapToObj(CodeAttributeSlot::column).toList();

    private final ObjectProvider<CliLedger> ledger;
    private final ObjectProvider<CommonCodeService> codes;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.CODE_SET;
    }

    @Override
    public Set<String> options() {
        Set<String> options = new java.util.HashSet<>(Set.of(NAME_EN, DESCRIPTION_EN, SORT, INACTIVE, DIRECTION));
        options.addAll(ATTRIBUTES);
        return Set.copyOf(options);
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (operands.size() < 3) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        if (operands.size() > 4) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String descriptionKo = operands.size() == 4 ? operands.get(3) : null;
        String nameEn = CliOptions.valueOrNull(context, NAME_EN);
        String descriptionEn = CliOptions.valueOrNull(context, DESCRIPTION_EN);
        // an absent --sort is null for the service (an existing code keeps its position, a new one gets the default); a
        // value that is no number is INVALID_OPTION_VALUE with the number format failure as its cause
        Integer sort = CliOptions.integerOrNull(context, SORT);
        CodeState state = CliOptions.flag(context, INACTIVE) ? CodeState.INACTIVE : CodeState.ACTIVE;
        // the direction of a RELATION_KIND code (GIVEN or CANONICAL); absent, a new code is CANONICAL and an existing code
        // keeps its direction; the service refuses any other value, and a direction on another group
        String direction = CliOptions.valueOrNull(context, DIRECTION);
        CliLedger target = DatabaseBeans.require(ledger);
        CodeCommand command = new CodeCommand(operands.get(0), operands.get(1), operands.get(2), nameEn, descriptionKo,
                descriptionEn, sort, state.name(), direction, attributes(context));
        CodeResult result = target.call(() -> DatabaseBeans.require(codes).set(command, target.actor()));
        output.info(messages.get("code-set.set", result.code().group().name(), result.code().code().value(),
                result.code().state().name(), String.valueOf(result.code().sortOrder()),
                String.valueOf(result.revision())));
    }

    /**
     * The attribute columns the command names, in the order of the columns: an absent option is null (the code keeps the
     * value), {@code --atrbNN=} with nothing after it is blank (the column is cleared). Null when no column is named.
     */
    private static @Nullable List<@Nullable String> attributes(CommandContext context) {
        List<@Nullable String> values = new java.util.ArrayList<>();
        boolean named = false;
        for (String option : ATTRIBUTES) {
            List<String> given = CliOptions.values(context, option);
            if (given == null) {
                values.add(null);
                continue;
            }
            if (given.size() > 1) {
                throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
            }
            named = true;
            values.add(given.isEmpty() ? "" : given.getFirst());
        }
        return named ? values : null;
    }
}
