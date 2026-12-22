// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.database.repository.CodeRevisionRepository;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.value.OwnerIdentity;

/** The codes that may be created. */
class CommonCodeServiceTest {

    private static final OwnerIdentity OWNER = OwnerIdentity.of("token:owner");

    private final CommonCodeRepository codes = mock(CommonCodeRepository.class);
    private final CommonCodeService service = new CommonCodeService(codes, mock(CodeRevisionRepository.class),
            mock(OwnerAuditWriter.class), mock(LinkRepository.class), mock(ProjectAttrRepository.class));

    private static CommonCodeService.CodeCommand command(String group, String code, String state) {
        return new CommonCodeService.CodeCommand(group, code, "이름", "Name", null, null, null, state);
    }

    @ParameterizedTest
    @EnumSource(value = LinkKind.class, mode = EnumSource.Mode.EXCLUDE, names = "RELATION")
    @DisplayName("the token of a structural link cannot become a relation kind")
    void structuralLinkTokensAreReserved(LinkKind kind) {
        ValidationIssue issue = catchThrowableOfType(ValidationException.class,
                () -> service.set(command("RELATION_KIND", kind.token(), "ACTIVE"), OWNER)).issues().getFirst();
        assertThat(issue.reason()).isEqualTo(ValidationReason.RESERVED_LINK_TOKEN);
        assertThat(issue.reasonArgs()).containsExactly(kind.token());
        verify(codes, never()).insert(any());
    }

    @Test
    @DisplayName("a relation kind of any other name is created; a state of invisible characters is none given")
    void otherRelationKindsAreCreated() {
        CommonCodeService.CodeResult created = service.set(command("RELATION_KIND", "supersedes", "\u00A0"), OWNER);
        assertThat(created.code().code().value()).isEqualTo("supersedes");
        assertThat(created.code().state()).isEqualTo(CodeState.ACTIVE);
        verify(codes).insert(created.code());
    }

    @Test
    @DisplayName("a kind of test cases is stored as it was checked, without its invisible edges; a control or format character is refused")
    void aTestCaseKindIsStoredAsChecked() {
        assertThat(service.set(command("TEST_CASE_KIND", " PERF\u00A0", "ACTIVE"), OWNER).code().code().value()).isEqualTo("PERF");
        assertThat(service.addIfAbsent(command("TEST_CASE_KIND", " LOAD ", "ACTIVE"), OWNER))
                .hasValueSatisfying(added -> assertThat(added.code().code().value()).isEqualTo("LOAD"));
        for (String code : List.of("\tPERF", "PERF\n", "\u202EPERF")) {
            assertThat(catchThrowableOfType(ValidationException.class,
                    () -> service.set(command("TEST_CASE_KIND", code, "ACTIVE"), OWNER)).issues().getFirst().reason()).as(code)
                    .isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        }
    }
}
