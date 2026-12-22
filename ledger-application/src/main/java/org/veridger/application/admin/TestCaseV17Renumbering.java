// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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
import org.veridger.domain.value.VisibleText;

/**
 * Per-project transactional worker for {@link TestCaseV17Backfill}: pins the project row (Tier 1), deterministically
 * classifies each pre-v17 test case into a {@code TEST_CASE_KIND} code, clips its title codepoint-safely to 300 chars
 * while preserving the full purpose text, atomically replaces its PK across all 6 child tables without relying on
 * {@code ON UPDATE CASCADE}, and synchronizes {@code test_case_seq}.
 */
@Service
@Transactional
public class TestCaseV17Renumbering {

    /**
     * The kinds that the backfill gives, in the order they are tried, each with the words that name it. {@link #MANUAL} and
     * {@link #UNIT} are the first and the last resort and have no word.
     */
    private enum InferredKind {
        MANUAL,
        SEC("sec", "security", "xss", "csrf", "ssrf", "authz", "injection", "symlink"),
        UI("ui", "screen", "screens", "viewport", "browser", "playwright", "css", "a11y", "accessibility"),
        CLI("cli"),
        MIG("migrate", "migration", "migrations", "upgrade", "flyway", "backfill"),
        E2E("e2e", "endtoend"),
        INT("integration", "repository", "repositories", "database", "postgres", "postgresql", "jdbc", "mcp",
                "controller"),
        UNIT;

        private final Set<String> words;

        InferredKind(String... words) {
            this.words = Set.of(words);
        }
    }

    /** "End to end" as the words of a name: the one kind that is written as several words. */
    private static final List<String> END_TO_END = List.of("end", "to", "end");
    /** The short form of "integration". In a name it is as often the type {@code int}, so only a whole tag or directory counts. */
    private static final String INTEGRATION_SHORT = "int";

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
        Set<String> stage1Kinds = new LinkedHashSet<>();
        for (TestCaseRepository.Case row : pending) {
            if (VisibleText.hasVisibleGlyph(row.kindCode())) {
                stage1Kinds.add(row.kindCode());
            }
            String kind = classifyKind(row);
            long seq = counters.getOrDefault(kind, 0L) + 1L;
            counters.put(kind, seq);
            String newId = TestCaseId.of(code, kind, seq).value();
            String rawPurpose = VisibleText.hasVisibleGlyph(row.purpose()) ? row.purpose() : row.id();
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
     * default {@code UNIT}. A word counts only as a whole word of the reference, the path or a tag, split at punctuation and at
     * the humps of a camel-case name.
     */
    public static String inferKind(@Nullable String existingKind, @Nullable String testRef,
            @Nullable String sourcePath, @Nullable String tags) {
        if (Objects.equals(existingKind, InferredKind.MANUAL.name()) || !VisibleText.hasVisibleGlyph(testRef)) {
            return InferredKind.MANUAL.name();
        }
        // an EnumSet is read in the order of the enum, which is the order the kinds are tried in
        Set<InferredKind> named = EnumSet.noneOf(InferredKind.class);
        for (String input : new @Nullable String[] {testRef, sourcePath, tags}) {
            List<String> words = input == null ? List.of() : words(input);
            for (InferredKind kind : InferredKind.values()) {
                if (words.stream().anyMatch(kind.words::contains)) {
                    named.add(kind);
                }
            }
            if (Collections.indexOfSubList(words, END_TO_END) >= 0) {
                named.add(InferredKind.E2E);
            }
        }
        if (hasPart(tags, ",") || hasPart(sourcePath, "[/\\\\]")) {
            named.add(InferredKind.INT);
        }
        return named.stream().findFirst().orElse(InferredKind.UNIT).name();
    }

    /** Whether one of the parts of {@code text} between the separators is {@link #INTEGRATION_SHORT}, in any case. */
    private static boolean hasPart(@Nullable String text, String separator) {
        return text != null && List.of(text.toLowerCase(Locale.ROOT).split(separator)).contains(INTEGRATION_SHORT);
    }

    /** The words of a name, a path or a list of tags, in order and in lower case. */
    private static List<String> words(String input) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (!Character.isLetterOrDigit(c)) {
                flushWord(cur, out);
                continue;
            }
            if (!cur.isEmpty() && isCamelBoundary(input, i, input.charAt(i - 1), c)) {
                flushWord(cur, out);
            }
            cur.append(Character.toLowerCase(c));
        }
        flushWord(cur, out);
        return out;
    }

    private static boolean isCamelBoundary(String s, int i, char prev, char cur) {
        if (Character.isLowerCase(prev) && Character.isUpperCase(cur)) {
            return true;
        }
        return Character.isUpperCase(prev) && Character.isUpperCase(cur)
                && i + 1 < s.length() && Character.isLowerCase(s.charAt(i + 1));
    }

    private static void flushWord(StringBuilder cur, List<String> out) {
        if (!cur.isEmpty()) {
            out.add(cur.toString());
            cur.setLength(0);
        }
    }
}
