// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.veridger.apptest.Refusals.refusal;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.HostKeyService.RegisterCommand;
import org.veridger.application.admin.ProjectAttributeService.DefinitionCommand;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.workrule.WorkRuleEnforcementPolicy;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.HostKeyRepository;
import org.veridger.database.repository.HostKeyStateRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.LedgerSessionRepository;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.AuthorId;
import org.veridger.testing.TestOwners;

/**
 * A value that holds only a control character or a line separator is something that was sent: it is refused as what it is, and
 * never read as a value that the caller left out.
 */
@VeridgerKind("UNIT")
class ControlCharacterIsNoBlankTest {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8030")
    @ParameterizedTest
    @CsvSource({"9, U+0009", "11, U+000B", "8232, U+2028"})
    @DisplayName("a session that has a name is not kept under it when the new name is a control character: the name is refused and nothing is granted")
    void aSessionName(int character, String name) {
        LedgerSessionRepository sessions = mock(LedgerSessionRepository.class);
        GrantService grants = mock(GrantService.class);
        when(sessions.findByAuthors(any())).thenReturn(List.of(new LedgerSession("claude:s1", 1L, "Named", LedgerSession.Flag.YES,
                LedgerSession.Flag.NO, 0L, NOW)));
        SessionAliasService aliases = new SessionAliasService(sessions, grants, mock(OwnerAuditWriter.class));

        assertThatThrownBy(() -> aliases.grant(new GrantCommand("claude:s1", "P1", List.of("read"), null, null),
                Character.toString(character), null, TestOwners.OWNER))
                .satisfies(refusal("session_alias", ValidationReason.CONTAINS_CONTROL_CHAR, name));
        verifyNoInteractions(grants);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8031")
    @ParameterizedTest
    @CsvSource({"9, U+0009", "11, U+000B", "8232, U+2028"})
    @DisplayName("the label of a host key that is a control character is refused for the character, not as a missing label")
    void aHostKeyLabel(int character, String name) {
        HostKeyService keys = new HostKeyService(mock(HostKeyStateRepository.class), mock(HostKeyRepository.class),
                mock(IdAllocator.class), mock(OwnerAuditWriter.class), CLOCK);

        assertThatThrownBy(() -> keys.register(new RegisterCommand(Character.toString(character), "key", null), TestOwners.OWNER))
                .satisfies(refusal("label", ValidationReason.CONTAINS_CONTROL_CHAR, name));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8032")
    @ParameterizedTest
    @CsvSource({"9, U+0009", "11, U+000B", "8232, U+2028"})
    @DisplayName("a control character as the type, code group or state of an attribute is refused, and the stored one is not taken in its place")
    void anAttributeDefinition(int character, String name) {
        ProjectAttrRepository attrs = mock(ProjectAttrRepository.class);
        ProjectAttributeService attributes = new ProjectAttributeService(attrs, mock(ProjectRepository.class),
                mock(ProjectPinner.class), mock(CommonCodeRepository.class), mock(WorkRuleEnforcementPolicy.class),
                mock(OwnerAuditWriter.class), mock(TestStandings.class), CLOCK);
        when(attrs.findDefinition("note")).thenReturn(Optional.of(ProjectAttrDef.of("note", "비고", "Note", AttributeFormat.TEXT,
                null, false, false, false, false, 1, null, null, 1, CodeState.ACTIVE, 1L, AuthorId.OWNER, NOW)));
        String sent = Character.toString(character);

        assertRefused("val_type", name, () -> attributes.define(definition(sent, null, null), TestOwners.OWNER));
        assertRefused("code_group", name, () -> attributes.define(definition("CODE", sent, null), TestOwners.OWNER));
        assertRefused("state", name, () -> attributes.define(definition(null, null, sent), TestOwners.OWNER));
        verify(attrs, never()).insertDefinition(any());
    }

    private static DefinitionCommand definition(@Nullable String type, @Nullable String group, @Nullable String state) {
        return new DefinitionCommand("note", null, null, type, group, null, null, null, null, null, null, null, state, 1L);
    }

    private static void assertRefused(String path, String name, ThrowingCallable change) {
        assertThatThrownBy(change).satisfies(refusal(path, ValidationReason.CONTAINS_CONTROL_CHAR, name));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8033")
    @ParameterizedTest
    @CsvSource({"9", "11", "8232"})
    @DisplayName("a control character beside a status or the name of an attribute is not cleaned away: the text names no status and another attribute")
    void aTokenOfAForm(int character) {
        String around = Character.toString(character);

        assertThatThrownBy(() -> MilestoneTab.parse(around))
                .satisfies(refusal("status", ValidationReason.UNKNOWN_VALUE, around));
        assertThat(MilestoneTab.parse(" closed ")).isEqualTo("CLOSED");
        assertThat(ProjectScreens.inputs(Map.of("attr_names", new String[] {"kind" + around, " kind "})))
                .extracting(ProjectAttrInput::attr).containsExactly("kind" + around, "kind");
    }
}
