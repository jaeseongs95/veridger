// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCaseV17BackfillRepository;
import org.veridger.database.repository.TestCaseV17BackfillRepository.ProjectRef;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TestCaseText;

/**
 * Per-project transactional worker for {@link TestCaseV17Backfill}: pins the project row (Tier 1), deterministically
 * classifies each pre-v17 test case into a {@code TEST_CASE_KIND} code, clips its title codepoint-safely to 300 chars
 * while preserving the full purpose text, atomically replaces its PK across all 6 child tables without relying on
 * {@code ON UPDATE CASCADE}, and synchronizes {@code test_case_seq}.
 */
@Service
@Transactional
public class TestCaseV17Renumbering {

    private final TestCaseV17BackfillRepository repo;
    private final ProjectPinner projectPinner;

    public TestCaseV17Renumbering(TestCaseV17BackfillRepository repo, ProjectPinner projectPinner) {
        this.repo = repo;
        this.projectPinner = projectPinner;
    }

    /** Projects that still contain pre-v17 test case rows where {@code id = prior_id}. */
    @Transactional(readOnly = true)
    List<ProjectRef> projectsNeedingBackfill() {
        return repo.projectsNeedingBackfill();
    }

    /**
     * Renumbers all pre-v17 test cases of one project inside a single transaction, or returns {@code null} when none
     * remain (idempotent across partial reruns).
     */
    TestCaseV17Backfill.Renumbered renumberProject(ProjectRef project) {
        projectPinner.pin(ProjectId.of(project.id()));
        List<TestCaseRepository.Case> pending = repo.unmigratedCases(project.id());
        if (pending.isEmpty()) {
            return null;
        }
        ProjectCode code = ProjectCode.of(project.code());
        Map<String, Long> counters = new HashMap<>(repo.maxMigratedKindSeqs(project.id()));
        for (TestCaseRepository.Case row : pending) {
            String kind = classifyKind(row);
            long seq = counters.getOrDefault(kind, 0L) + 1L;
            counters.put(kind, seq);
            String newId = TestCaseId.of(code, kind, seq).value();
            String rawPurpose = row.purpose() != null && !row.purpose().isBlank() ? row.purpose() : row.id();
            String newPurpose = TestCaseText.clipPurpose(rawPurpose);
            if (newPurpose.isEmpty()) {
                newPurpose = TestCaseText.clipPurpose(row.testRef());
            }
            if (newPurpose.isEmpty()) {
                newPurpose = newId;
            }
            String newTitle = TestCaseText.clipTitle(newPurpose);
            if (newTitle.isEmpty()) {
                newTitle = newId;
            }
            repo.renumberCase(row, newId, kind, seq, newTitle, newPurpose);
        }
        for (Map.Entry<String, Long> entry : counters.entrySet()) {
            repo.syncKindSeq(project.id(), entry.getKey(), entry.getValue());
        }
        return new TestCaseV17Backfill.Renumbered(project.id(), project.code(), pending.size());
    }

    /**
     * Deterministic classification priority matching the approved v17 migration design:
     * {@code MANUAL} (from V56 stage-1 kind_code or missing test_ref) -> {@code SEC} -> {@code UI} -> {@code CLI}
     * -> {@code MIG} -> {@code E2E} -> {@code INT} -> default {@code UNIT}.
     */
    static String classifyKind(TestCaseRepository.Case row) {
        return inferKind(row.kindCode(), row.testRef(), row.sourcePath(), row.tags());
    }

    /**
     * Deterministic kind classification shared by Stage 2 backfill and {@code ledger-cli tests-scan}:
     * {@code MANUAL} -> {@code SEC} -> {@code UI} -> {@code CLI} -> {@code MIG} -> {@code E2E} -> {@code INT} ->
     * default {@code UNIT}.
     */
    public static String inferKind(String existingKind, String testRef, String sourcePath, String tags) {
        if ("MANUAL".equals(existingKind) || testRef == null || testRef.isBlank()) {
            return "MANUAL";
        }
        String combined = (nonNull(testRef) + " " + nonNull(sourcePath) + " " + nonNull(tags))
                .toLowerCase(Locale.ROOT);
        if (containsAny(combined, "security", "sec-", "xss", "csrf", "ssrf", "authz", "audit", "injection", "symlink")) {
            return "SEC";
        }
        if (containsAny(combined, "screen", "viewport", "browser", "playwright", "css", "admin-web", "ui", "a11y",
                "template")) {
            return "UI";
        }
        if (containsAny(combined, "ledger-cli", "/cli/", "\\cli\\", "cli", "command")) {
            return "CLI";
        }
        if (containsAny(combined, "migrat", "upgrade", "schema")) {
            return "MIG";
        }
        if (containsAny(combined, "e2e", "endtoend", "end_to_end", "integration")) {
            return combined.contains("e2e") || combined.contains("endtoend") || combined.contains("end_to_end")
                    ? "E2E" : "INT";
        }
        if (containsAny(combined, "repository", "database", "postgres", "jdbc", "mcp", "controller")) {
            return "INT";
        }
        return "UNIT";
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    private static boolean containsAny(String haystack, String... needles) {
        for (String needle : needles) {
            if (haystack.contains(needle)) {
                return true;
            }
        }
        return false;
    }
}
