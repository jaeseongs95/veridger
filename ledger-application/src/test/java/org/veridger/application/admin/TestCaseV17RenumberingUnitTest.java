// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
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
}
