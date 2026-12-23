// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.veridger.adapter.junit5.ManifestFormat;
import org.veridger.cli.tests.MigrationFiles.CaseTests;
import org.veridger.cli.tests.MigrationFiles.Cases;
import org.veridger.cli.tests.MigrationFiles.NewKind;
import org.veridger.cli.tests.MigrationFiles.OtherKind;
import org.veridger.cli.tests.MigrationFiles.Report;
import org.veridger.cli.tests.MigrationFiles.StoredCase;
import org.veridger.cli.tests.MigrationFiles.TestCases;
import org.veridger.cli.tests.MigrationFiles.Unclear;
import org.veridger.cli.tests.MigrationFiles.UnpairedTest;
import org.veridger.cli.tests.MigrationSource.Edit;
import org.veridger.cli.tests.MigrationSource.Holder;
import org.veridger.cli.tests.MigrationSource.Imports;
import org.veridger.cli.tests.MigrationSource.OldTest;
import org.veridger.cli.tests.MigrationSource.OuterMarker;

/**
 * Decides what the sources of Veridger 17 are changed to: which kind each class states and which number each test gets. Only what
 * is certain becomes an edit; everything else goes into the report.
 *
 * <p>A class has the kind that its tests declare, or else the one that the rules give its path; two kinds among its tests decide
 * nothing. A test gets the number of the test case whose stored name is one of its own, when no other test claims it and the
 * number has the kind of the class.
 */
final class MigrationPlanner {

    /** The edits by the path of their file, the report, and the test cases that need a number of another kind. */
    record Decision(Map<String, List<Edit>> edits, Report report, List<NewKind> renumber) {
    }

    /** A holder with its file, and the kind that it states or gets; the kind is null when {@code reason} says why it has none. */
    private record Decided(MigrationSource source, Holder holder, @Nullable String kind, @Nullable String reason) {

        boolean isNew() {
            return holder.kind() == null && kind != null;
        }
    }

    /** A test of a file. */
    private record Place(MigrationSource source, OldTest test) {
    }

    private final List<MigrationSource> sources;
    private final TestKindRules rules;
    private final @Nullable Cases cases;
    private final Map<String, Decided> holders = new LinkedHashMap<>();
    private final Map<OldTest, String> newNumbers = new HashMap<>();
    private final List<Unclear> unreadable = new ArrayList<>();
    private final List<UnpairedTest> withoutCase = new ArrayList<>();
    private final List<TestCases> withSeveralCases = new ArrayList<>();
    private final List<CaseTests> withSeveralTests = new ArrayList<>();
    private final List<OtherKind> otherKinds = new ArrayList<>();
    private int paired;

    private MigrationPlanner(List<MigrationSource> sources, TestKindRules rules, @Nullable Cases cases) {
        this.sources = sources;
        this.rules = rules;
        this.cases = cases;
    }

    /** @param cases the test cases of the project, or null when only the kinds are to be written */
    static Decision decide(List<MigrationSource> sources, TestKindRules rules, @Nullable Cases cases) {
        return new MigrationPlanner(sources, rules, cases).decision();
    }

    private Decision decision() {
        decideKinds();
        for (MigrationSource source : sources) {
            source.tests().stream().filter(OldTest::marked).forEach(test -> addRefusal(source, test));
        }
        List<StoredCase> withoutTest = cases == null ? null : pair(cases.cases());
        Map<String, List<Edit>> edits = new TreeMap<>();
        List<String> markersLeft = new ArrayList<>();
        for (MigrationSource source : sources) {
            List<Edit> ofFile = edits(source, markersLeft);
            if (!ofFile.isEmpty()) {
                edits.put(source.path(), ofFile);
            }
        }
        List<OldTest> tests = sources.stream().flatMap(source -> source.tests().stream()).toList();
        boolean isPaired = cases != null;
        Report report = new Report(tests.size(), (int) tests.stream().filter(test -> !test.caseIds().isEmpty()).count(),
                isPaired ? paired : null,
                (int) tests.stream().filter(test -> test.marked() && !newNumbers.containsKey(test)).count(),
                holders.values().stream().filter(decided -> decided.kind == null).map(decided -> new Unclear(decided.holder.name(),
                        decided.source.path(), Objects.requireNonNull(decided.reason))).toList(),
                unreadable, isPaired ? withoutCase : null, isPaired ? withSeveralCases : null, withoutTest,
                isPaired ? withSeveralTests : null, isPaired ? otherKinds : null, markersLeft);
        return new Decision(edits, report, otherKinds.stream().map(found -> new NewKind(found.caseId(), found.kind())).toList());
    }

    // --- the kinds

    private void decideKinds() {
        Map<String, List<OldTest>> testsOf = new HashMap<>();
        for (MigrationSource source : sources) {
            source.tests().forEach(test -> test.holders()
                    .forEach(key -> testsOf.computeIfAbsent(key, _ -> new ArrayList<>()).add(test)));
        }
        for (MigrationSource source : sources) {
            for (Holder holder : source.holders()) {
                holders.put(holder.key(), decide(source, holder, testsOf.getOrDefault(holder.key(), List.of())));
            }
        }
        // the tests of a shared superclass have one kind, whichever class runs them
        for (MigrationSource source : sources) {
            source.tests().forEach(this::checkOneKind);
        }
    }

    private Decided decide(MigrationSource source, Holder holder, List<OldTest> tests) {
        Imports imports = Objects.requireNonNull(source.imports(), "a file with a kind has a place for its imports");
        if (holder.refusal() != null || holder.kind() != null) {
            return new Decided(source, holder, holder.refusal() == null ? holder.kind() : null, holder.refusal());
        }
        String ofPath = rules.kindOf(source.path());
        Set<String> kinds = new LinkedHashSet<>();
        for (OldTest test : tests) {
            String kind = test.kind() == null ? ofPath : test.kind();
            if (kind == null) {
                return new Decided(source, holder, null, "no rule gives its path a kind");
            }
            kinds.add(kind);
        }
        if (kinds.size() > 1) {
            return new Decided(source, holder, null, "its tests have several kinds: " + String.join(", ", kinds));
        }
        if (imports.refusal() != null) {
            return new Decided(source, holder, null, imports.refusal());
        }
        String kind = kinds.iterator().next();
        try {
            return new Decided(source, holder, ManifestFormat.checkKind(kind), null);
        } catch (IllegalArgumentException refused) {
            return new Decided(source, holder, null, refused.getMessage());
        }
    }

    private void checkOneKind(OldTest test) {
        List<Decided> known = test.holders().stream().map(holders::get).filter(decided -> decided.kind != null).toList();
        if (known.stream().map(Decided::kind).distinct().count() < 2) {
            return;
        }
        for (Decided decided : known) {
            if (decided.isNew()) {
                holders.put(decided.holder.key(), new Decided(decided.source, decided.holder, null,
                        "classes of different kinds run its test " + test.name()));
            }
        }
    }

    /** The kind of the classes that run a test, or null when one of them has none. */
    private @Nullable String kindOf(OldTest test) {
        Set<String> kinds = new HashSet<>();
        for (String key : test.holders()) {
            String kind = Objects.requireNonNull(holders.get(key)).kind;
            if (kind == null) {
                return null;
            }
            kinds.add(kind);
        }
        return kinds.size() == 1 ? kinds.iterator().next() : null;
    }

    // --- the numbers

    /** Pairs the tests with {@code stored} and answers the test cases that no test belongs to. */
    private List<StoredCase> pair(List<StoredCase> stored) {
        Map<String, StoredCase> byRef = new HashMap<>();
        Map<String, List<StoredCase>> byRows = new HashMap<>();
        for (StoredCase one : stored) {
            String ref = normalized(one.testRef());
            byRef.put(ref, one);
            int rows = ref.indexOf('[');
            if (rows > 0 && ref.endsWith("]")) {
                byRows.computeIfAbsent(ref.substring(0, rows), _ -> new ArrayList<>()).add(one);
            }
        }
        Map<String, List<String>> claims = new LinkedHashMap<>();
        Map<Place, StoredCase> pairs = new LinkedHashMap<>();
        for (MigrationSource source : sources) {
            for (OldTest test : source.tests()) {
                Set<StoredCase> found = new LinkedHashSet<>();
                for (String ref : test.caseIds().isEmpty() ? test.refs() : List.<String>of()) {
                    StoredCase exact = byRef.get(normalized(ref));
                    if (exact != null) {
                        found.add(exact);
                    } else if (!test.declaredRef()) {
                        // the rows of a parametrized pytest function had a test case each
                        found.addAll(byRows.getOrDefault(normalized(ref), List.of()));
                    }
                }
                test.caseIds().forEach(id -> claim(claims, id, test));
                found.forEach(one -> claim(claims, one.caseId(), test));
                pairs.putAll(clearPair(new Place(source, test), found));
            }
        }
        claims.forEach((caseId, tests) -> {
            if (tests.size() > 1) {
                withSeveralTests.add(new CaseTests(caseId, tests));
            }
        });
        pairs.forEach((place, one) -> {
            if (Objects.requireNonNull(claims.get(one.caseId())).size() == 1) {
                take(place, one.caseId());
            }
        });
        return stored.stream().filter(one -> !claims.containsKey(one.caseId())).toList();
    }

    private static void claim(Map<String, List<String>> claims, String caseId, OldTest test) {
        claims.computeIfAbsent(caseId, _ -> new ArrayList<>()).add(test.name());
    }

    /** The pair of the test when exactly one test case was found by its whole name; everything else goes into the report. */
    private Map<Place, StoredCase> clearPair(Place place, Set<StoredCase> found) {
        OldTest test = place.test;
        String path = place.source.path();
        if (!test.caseIds().isEmpty()) {
            return Map.of();
        }
        if (test.refusal() != null && (test.marked() || !found.isEmpty())) {
            if (!test.marked()) {
                addRefusal(place.source, test);
            }
            return Map.of();
        }
        if (found.isEmpty()) {
            withoutCase.add(new UnpairedTest(test.name(), path, test.refs()));
            return Map.of();
        }
        StoredCase one = found.iterator().next();
        boolean isWhole = test.refs().stream().map(MigrationPlanner::normalized).anyMatch(normalized(one.testRef())::equals);
        if (found.size() > 1 || !isWhole) {
            withSeveralCases.add(new TestCases(test.name(), path, found.stream().map(StoredCase::caseId).toList()));
            return Map.of();
        }
        return Map.of(place, one);
    }

    private void addRefusal(MigrationSource source, OldTest test) {
        if (test.refusal() != null) {
            unreadable.add(new Unclear(test.name(), source.path(), test.refusal()));
        }
    }

    private void take(Place place, String caseId) {
        paired++;
        String kind = kindOf(place.test);
        if (kind == null) {
            return;
        }
        if (Objects.equals(kind, ManifestFormat.kindOfCaseId(caseId))) {
            newNumbers.put(place.test, caseId);
        } else {
            otherKinds.add(new OtherKind(caseId, kind, place.test.name(), place.source.path()));
        }
    }

    /** A name as Veridger 17 stored it. */
    private static String normalized(String ref) {
        return Normalizer.normalize(ref.strip(), Normalizer.Form.NFC);
    }

    // --- the edits

    private List<Edit> edits(MigrationSource source, List<String> markersLeft) {
        List<Edit> kinds = new ArrayList<>();
        for (Holder holder : source.holders()) {
            Decided decided = Objects.requireNonNull(holders.get(holder.key()));
            if (decided.isNew()) {
                holder.edits().forEach(edit -> kinds.add(filled(edit, MigrationSource.KIND, Objects.requireNonNull(decided.kind))));
            }
        }
        List<Edit> numbers = new ArrayList<>();
        for (OldTest test : source.tests()) {
            String caseId = newNumbers.get(test);
            if (caseId != null) {
                test.edits().forEach(edit -> numbers.add(filled(edit, MigrationSource.CASE, caseId)));
            }
        }
        List<Edit> all = new ArrayList<>();
        Imports imports = source.imports();
        if (imports != null) {
            List<String> names = new ArrayList<>();
            if (!numbers.isEmpty() && imports.caseName() != null) {
                names.add(imports.caseName());
            }
            if (!kinds.isEmpty() && imports.kindName() != null) {
                names.add(imports.kindName());
            }
            if (!names.isEmpty()) {
                all.add(new Edit(imports.at(), imports.at(),
                        imports.before() + String.join(imports.separator(), names) + imports.after()));
            }
        }
        all.addAll(kinds);
        all.addAll(numbers);
        for (OuterMarker marker : source.outerMarkers()) {
            boolean isDone = marker.tests().stream().map(source.tests()::get)
                    .allMatch(test -> !test.caseIds().isEmpty() || newNumbers.containsKey(test));
            if (isDone && !marker.edits().isEmpty()) {
                all.addAll(marker.edits());
            } else {
                markersLeft.add(marker.name());
            }
        }
        return all;
    }

    private static Edit filled(Edit edit, String placeholder, String value) {
        return new Edit(edit.start(), edit.end(), edit.text().replace(placeholder, value));
    }
}
