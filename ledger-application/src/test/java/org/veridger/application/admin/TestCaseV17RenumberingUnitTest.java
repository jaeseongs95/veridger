// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCaseV17BackfillRepository;
import org.veridger.domain.rule.TestCaseState;

class TestCaseV17RenumberingUnitTest {

    private static final Instant T0 = Instant.parse("2026-12-16T00:00:00Z");

    @Test
    @DisplayName("TestCaseV17Renumbering returns null when pending is empty and handles fallback purpose/title and acronym tokenization")
    void renumberingEmptyFallbackAndAcronyms() {
        TestCaseV17BackfillRepository repo = mock(TestCaseV17BackfillRepository.class);
        ProjectPinner pinner = mock(ProjectPinner.class);
        TestCaseV17Renumbering worker = new TestCaseV17Renumbering(repo, pinner);

        // Empty pending list -> returns null
        when(repo.unmigratedCases("p1")).thenReturn(List.of());
        assertThat(worker.renumberProject(new TestCaseV17Renumbering.BackfillProject("p1", "DEMO"))).isNull();

        // Control-char-only purpose falls back to testRef, and when testRef is also blank/control-only falls back to newId
        TestCaseRepository.Case ctrlPurposeWithRef = new TestCaseRepository.Case(
                "DEMO-TC-000001", "p1", "", 1, 1, "DEMO-TC-000001", "\u0007\u0008",
                null, null, null, null, "org.example.XMLHttpSecTest.check", "a".repeat(64), "a".repeat(64),
                "junit5", "", null, "DEMO-TC-000001", TestCaseState.ACTIVE, 0, "user:a", T0, "user:a", T0);
        TestCaseRepository.Case ctrlPurposeNoRef = new TestCaseRepository.Case(
                "DEMO-TC-000002", "p1", "MANUAL", 2, 2, "DEMO-TC-000002", "\u0007",
                null, null, null, null, null, null, "manual:DEMO-TC-000002",
                null, null, "", "DEMO-TC-000002", TestCaseState.ACTIVE, 0, "user:a", T0, "user:a", T0);
        when(repo.unmigratedCases("p2")).thenReturn(List.of(ctrlPurposeWithRef, ctrlPurposeNoRef));
        when(repo.maxMigratedKindSeqs("p2")).thenReturn(Map.of());

        TestCaseV17Backfill.Renumbered done = worker.renumberProject(
                new TestCaseV17Renumbering.BackfillProject("p2", "DEMO"));
        assertThat(done).isEqualTo(new TestCaseV17Backfill.Renumbered("p2", "DEMO", 2));
        verify(repo).renumberCase(eq(ctrlPurposeWithRef), eq("DEMO-TC-SEC-0001"), eq("SEC"), eq(1L),
                eq("org.example.XMLHttpSecTest.check"), eq("org.example.XMLHttpSecTest.check"));
        verify(repo).renumberCase(eq(ctrlPurposeNoRef), eq("DEMO-TC-MANUAL-0001"), eq("MANUAL"), eq(1L),
                eq("DEMO-TC-MANUAL-0001"), eq("DEMO-TC-MANUAL-0001"));
        verify(repo).syncKindSeq(eq("p2"), eq("SEC"), anyLong());
        verify(repo).syncKindSeq(eq("p2"), eq("MANUAL"), anyLong());

        // Acronym camelCase boundaries
        assertThat(TestCaseV17Renumbering.inferKind("UNIT", "com.acme.HTTPSecGuardTest.run", null, null))
                .isEqualTo("SEC");
        assertThat(TestCaseV17Renumbering.inferKind("UNIT", "com.acme.OAuthUIView.show", "", ""))
                .isEqualTo("UI");
        assertThat(TestCaseV17Renumbering.inferKind("UNIT", "   ", null, null)).isEqualTo("MANUAL");
        assertThat(TestCaseV17Renumbering.inferKind("UNIT", "com.acme.PlainCalcTest.add", null, null))
                .isEqualTo("UNIT");
    }

    @Test
    @DisplayName("the int type in a name is no integration test; int counts as a whole tag or a whole directory")
    void intInANameIsNotIntegration() {
        for (String ref : List.of("com.acme.MathTest#intValue", "demo.MathTest.adds(int, int)", "parses_int_values")) {
            assertThat(TestCaseV17Renumbering.inferKind("UNIT", ref, "src/test/IntMathTest.java", "print,int-math")).as(ref)
                    .isEqualTo("UNIT");
        }
        assertThat(TestCaseV17Renumbering.inferKind("UNIT", "adds", null, "smoke,INT")).isEqualTo("INT");
        assertThat(TestCaseV17Renumbering.inferKind("UNIT", "adds", "tests/int/test_math.py", null)).isEqualTo("INT");
        assertThat(TestCaseV17Renumbering.inferKind("UNIT", "adds", "tests\\int\\test_math.py", null)).isEqualTo("INT");
    }

    @Test
    @DisplayName("end to end is recognised however it is written, and only as those words in that order")
    void endToEndIsRecognisedInEveryForm() {
        for (String ref : List.of("com.acme.LoginEndToEndTest#ok", "end_to_end_login", "login end-to-end", "login e2e", "EndToEnd")) {
            assertThat(TestCaseV17Renumbering.inferKind("UNIT", ref, null, null)).as(ref).isEqualTo("E2E");
        }
        for (String ref : List.of("reads to the end", "appends from end to start", "weekend_to_endpoint")) {
            assertThat(TestCaseV17Renumbering.inferKind("UNIT", ref, null, null)).as(ref).isEqualTo("UNIT");
        }
        assertThat(TestCaseV17Renumbering.inferKind("UNIT", "front end", "to/end/A.java", null)).isEqualTo("UNIT");
    }

    @Test
    @DisplayName("a case that names several kinds gets the first of the documented order, and a reference of invisible characters is a manual case")
    void theOrderOfTheKindsDecides() {
        assertThat(TestCaseV17Renumbering.inferKind("UNIT", "RepositoryMigrationTest", "e2e/A.java", null)).isEqualTo("MIG");
        assertThat(TestCaseV17Renumbering.inferKind("UNIT", "LoginE2eTest repository", null, "security")).isEqualTo("SEC");
        assertThat(TestCaseV17Renumbering.inferKind("UNIT", Character.toString(0x3164), null, null)).isEqualTo("MANUAL");
    }
}
