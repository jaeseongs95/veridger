// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.veridger.apptest.Refusals.refusal;

import java.util.OptionalLong;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.write.WriteResult.CorrectResult;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.testing.TestOwners;

/** VER-30 (unit): the owner's retraction finds the CREATE row of the record and corrects it as a console write. */
@VeridgerKind("UNIT")
class ConsoleRetractionServiceTest {

    private final CorrectOperation operation = mock(CorrectOperation.class);
    private final VerificationRepository verifications = mock(VerificationRepository.class);
    private final ConsoleRetractionService service = new ConsoleRetractionService(operation, verifications);

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1506")
    @Test
    @DisplayName("VER-30: an unknown record is NOT_FOUND and corrects nothing; a malformed id is refused before any read")
    void unknownRecord() {
        when(verifications.creation("WEB-VER-0009")).thenReturn(OptionalLong.empty());

        assertThatThrownBy(() -> service.retract(TestOwners.OWNER, "key-1", "WEB-VER-0009", "written in error"))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
        assertThatThrownBy(() -> service.retract(TestOwners.OWNER, "key-1", "not an id", "written in error"))
                .satisfies(refusal("verification_id", ValidationReason.VERIFICATION_ID_FORMAT));
        verifyNoInteractions(operation);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1505")
    @Test
    @DisplayName("VER-30: a known record is corrected through its CREATE row by the console with the owner's key and reason")
    void knownRecord() {
        CorrectResult corrected = new CorrectResult(WriteStatus.COMMITTED, 41L, 77L, "user:owner", "ledger_reviewer");
        when(verifications.creation("WEB-VER-0001")).thenReturn(OptionalLong.of(41L));
        when(operation.runAsConsole(any(CorrectCommand.class))).thenReturn(corrected);

        assertThat(service.retract(TestOwners.OWNER, "key-2", "WEB-VER-0001", "written in error")).isSameAs(corrected);
        verify(operation).runAsConsole(new CorrectCommand("key-2", 41L, "written in error"));
    }
}
