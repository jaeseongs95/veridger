// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCaseV17BackfillRepository;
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

    /** Application-layer project handle for Stage 2 renumbering. */
    public record BackfillProject(String id, String code) {
    }

    /** Projects that still contain pre-v17 test case rows where {@code id = prior_id}. */
    @Transactional(readOnly = true)
    public List<BackfillProject> projectsNeedingBackfill() {
        return repo.projectsNeedingBackfill().stream()
                .map(p -> new BackfillProject(p.id(), p.code()))
                .toList();
    }

    /**
     * Renumbers all pre-v17 test cases of one project inside a single transaction, or returns {@code null} when none
     * remain (idempotent across partial reruns).
     */
    public TestCaseV17Backfill.@Nullable Renumbered renumberProject(BackfillProject project) {
        projectPinner.pin(ProjectId.of(project.id()));
        List<TestCaseRepository.Case> pending = repo.unmigratedCases(project.id());
        if (pending.isEmpty()) {
            return null;
        }
        ProjectCode code = ProjectCode.of(project.code());
        Map<String, Long> counters = new HashMap<>(repo.maxMigratedKindSeqs(project.id()));
        java.util.Set<String> stage1Kinds = new java.util.LinkedHashSet<>();
        for (TestCaseRepository.Case row : pending) {
            if (!row.kindCode().isBlank()) {
                stage1Kinds.add(row.kindCode());
            }
            String kind = classifyKind(row);
            long seq = counters.getOrDefault(kind, 0L) + 1L;
            counters.put(kind, seq);
            String newId = TestCaseId.of(code, kind, seq).value();
            String rawPurpose = !row.purpose().isBlank() ? row.purpose() : row.id();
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
        for (String stage1Kind : stage1Kinds) {
            counters.putIfAbsent(stage1Kind, 0L);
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
     * Deterministic token-boundary kind classification for Stage 2 v17 migration backfill:
     * {@code MANUAL} -> {@code SEC} -> {@code UI} -> {@code CLI} -> {@code MIG} -> {@code E2E} -> {@code INT} ->
     * default {@code UNIT}.
     */
    public static String inferKind(@Nullable String existingKind, @Nullable String testRef,
            @Nullable String sourcePath, @Nullable String tags) {
        if ("MANUAL".equals(existingKind) || testRef == null || testRef.isBlank()) {
            return "MANUAL";
        }
        java.util.Set<String> tokens = tokenize(testRef, sourcePath, tags);
        if (containsAnyToken(tokens, "sec", "security", "xss", "csrf", "ssrf", "authz", "injection", "symlink")) {
            return "SEC";
        }
        if (containsAnyToken(tokens, "ui", "screen", "screens", "viewport", "browser", "playwright", "css", "a11y",
                "accessibility")) {
            return "UI";
        }
        if (containsAnyToken(tokens, "cli")) {
            return "CLI";
        }
        if (containsAnyToken(tokens, "migrate", "migration", "migrations", "upgrade", "flyway", "backfill")) {
            return "MIG";
        }
        if (containsAnyToken(tokens, "e2e", "endtoend")) {
            return "E2E";
        }
        if (containsAnyToken(tokens, "int", "integration", "repository", "repositories", "database", "postgres",
                "postgresql", "jdbc", "mcp", "controller")) {
            return "INT";
        }
        return "UNIT";
    }

    private static java.util.Set<String> tokenize(@Nullable String... inputs) {
        java.util.Set<String> out = new java.util.HashSet<>();
        StringBuilder cur = new StringBuilder();
        for (String input : inputs) {
            if (input == null || input.isEmpty()) {
                continue;
            }
            for (int i = 0; i < input.length(); i++) {
                char c = input.charAt(i);
                if (!Character.isLetterOrDigit(c)) {
                    flushToken(cur, out);
                    continue;
                }
                if (!cur.isEmpty() && isCamelBoundary(input, i, input.charAt(i - 1), c)) {
                    flushToken(cur, out);
                }
                cur.append(Character.toLowerCase(c));
            }
            flushToken(cur, out);
        }
        return out;
    }

    private static boolean isCamelBoundary(String s, int i, char prev, char cur) {
        if (Character.isLowerCase(prev) && Character.isUpperCase(cur)) {
            return true;
        }
        return Character.isUpperCase(prev) && Character.isUpperCase(cur)
                && i + 1 < s.length() && Character.isLowerCase(s.charAt(i + 1));
    }

    private static void flushToken(StringBuilder cur, java.util.Set<String> out) {
        if (!cur.isEmpty()) {
            out.add(cur.toString());
            cur.setLength(0);
        }
    }

    private static boolean containsAnyToken(java.util.Set<String> tokens, String... needles) {
        for (String needle : needles) {
            if (tokens.contains(needle)) {
                return true;
            }
        }
        return false;
    }
}
