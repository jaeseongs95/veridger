// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.code;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.DefaultApplicationArguments;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.admin.CommonCodeService.CodeResult;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.CommandLines;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.commandline.testing.Calls;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.servertool.database.CliLedger;

/**
 * Boundary tests for {@link CodeSetCommand} attribute column option parsing (duplicate flag rejection and empty
 * clearing flag).
 */
@VeridgerKind("UNIT")
class CodeSetCommandBoundaryTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6262")
    @Test
    @DisplayName("CodeSetCommand rejects duplicate --atrbNN options and converts valueless --atrbNN into blank clearing entry")
    void rejectsDuplicateAtrbAndHandlesEmptyClearOption() {
        CliLedger ledger = mock(CliLedger.class);
        CommonCodeService codes = mock(CommonCodeService.class);
        CliMessages messages = mock(CliMessages.class);
        CliOutput output = mock(CliOutput.class);
        ObjectProvider<CliLedger> provider = singletonProvider(ledger);
        ObjectProvider<CommonCodeService> codesProvider = singletonProvider(codes);
        when(ledger.actor()).thenReturn(OwnerIdentity.of("cli:test"));
        when(ledger.call(any())).thenAnswer(inv -> {
            Supplier<?> supplier = inv.getArgument(0);
            return supplier.get();
        });
        CommonCode saved = new CommonCode(CodeGroup.PROJECT_KIND, CodeValue.of("WEB"), "웹", "Web",
                null, null, 1, CodeState.ACTIVE, CodeDirection.CANONICAL, AuthorId.OWNER);
        when(codes.set(any(), any())).thenReturn(new CodeResult(saved, 0L, 1L));
        when(messages.get(anyString(), any(String[].class))).thenReturn("saved");

        CodeSetCommand command = new CodeSetCommand(provider, codesProvider, output, messages);

        // Duplicate --atrb01 option fails with TOO_MANY_ARGUMENTS
        DefaultApplicationArguments duplicate = new DefaultApplicationArguments(
                "code-set", "PROJECT_KIND", "WEB", "웹", "--atrb01=Y", "--atrb01=N");
        List<String> operands = List.of("PROJECT_KIND", "WEB", "웹");
        assertThatThrownBy(() -> CommandLines.run(command, operands, duplicate, Calls.silent()))
                .isInstanceOf(UsageException.class)
                .extracting(ex -> ((UsageException) ex).code())
                .isEqualTo(ErrorCode.TOO_MANY_ARGUMENTS);

        // Valueless --atrb01 clears that slot with empty string ""
        DefaultApplicationArguments clearing = new DefaultApplicationArguments(
                "code-set", "PROJECT_KIND", "WEB", "웹", "--atrb01");
        CommandLines.run(command, operands, clearing, Calls.silent());

        ArgumentCaptor<CodeCommand> captor = ArgumentCaptor.forClass(CodeCommand.class);
        verify(codes).set(captor.capture(), any());
        List<@Nullable String> capturedAtrb = captor.getValue().attributes();
        assertThat(capturedAtrb).hasSize(10);
        assertThat(capturedAtrb.getFirst()).isEqualTo("");
        assertThat(capturedAtrb.subList(1, 10)).containsOnlyNulls();
    }

    private static <T> ObjectProvider<T> singletonProvider(T value) {
        return new ObjectProvider<>() {
            @Override
            public T getIfAvailable() {
                return value;
            }
        };
    }
}
