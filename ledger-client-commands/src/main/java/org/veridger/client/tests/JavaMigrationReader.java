// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.client.tests.JavaSourceFile.Annotation;
import org.veridger.client.tests.JavaSourceFile.Import;
import org.veridger.client.tests.JavaSourceFile.Type;
import org.veridger.client.tests.JavaSourceFile.Value;
import org.veridger.client.tests.JavaTestFinder.JavaTest;
import org.veridger.client.tests.JavaTestFinder.Run;
import org.veridger.client.tests.MigrationSource.Edit;
import org.veridger.client.tests.MigrationSource.Holder;
import org.veridger.client.tests.MigrationSource.Imports;
import org.veridger.client.tests.MigrationSource.OldTest;
import org.veridger.client.tests.MigrationSource.OuterMarker;

/**
 * Reads what the {@code @VeridgerCase} of Veridger 17 says in Java sources: {@code kind} and {@code testRef} on a method, and
 * {@code kind} on a class around it. The tests and the classes that run them are found as {@code tests-scan} finds them.
 */
final class JavaMigrationReader {

    private static final String PACKAGE = "org.veridger.adapter.junit5";
    private static final String VALUE = "value";

    /** A source file with its text, which must be the one that it was parsed from. */
    record Source(JavaSourceFile file, String text) {
    }

    /** The kind that old markers declare for a test: null for none, and unreadable when only a compiler can tell it. */
    private record DeclaredKind(@Nullable String kind, boolean unreadable) {
    }

    private final JavaTestFinder finder;
    private final Map<JavaSourceFile, String> texts = new LinkedHashMap<>();
    private final Map<JavaSourceFile, Map<String, Holder>> holders = new LinkedHashMap<>();
    private final Map<JavaSourceFile, List<JavaTest>> tests = new LinkedHashMap<>();

    private JavaMigrationReader(List<Source> sources) {
        this.finder = new JavaTestFinder(sources.stream().map(Source::file).toList());
        for (Source source : sources) {
            texts.put(source.file, source.text);
            holders.put(source.file, new LinkedHashMap<>());
            tests.put(source.file, new ArrayList<>());
        }
        finder.tests().forEach(test -> tests.get(test.type().file()).add(test));
    }

    static List<MigrationSource> read(List<Source> sources) {
        return new JavaMigrationReader(sources).sources();
    }

    private List<MigrationSource> sources() {
        // a test may have its kind from a class of another file, so the holders are complete once every test is read
        Map<JavaSourceFile, List<OldTest>> read = new LinkedHashMap<>();
        tests.forEach((file, found) -> read.put(file, found.stream().map(this::readTest).toList()));
        return read.entrySet().stream().map(entry -> {
            JavaSourceFile file = entry.getKey();
            return new MigrationSource(file.path(), imports(file), List.copyOf(holders.get(file).values()), entry.getValue(),
                    outerMarkers(file));
        }).toList();
    }

    private OldTest readTest(JavaTest test) {
        Set<Run> runs = finder.runsOf(test);
        DeclaredKind declared = declaredKind(test);
        List<String> keys = runs.stream().map(Run::top).distinct().map(top -> holder(top, test, declared)).toList();
        Annotation marker = test.method().annotation(JavaTestFinder.CASE_ANNOTATION);
        boolean numbered = marker != null && Objects.equals(marker.values().keySet(), Set.of(VALUE));
        boolean marked = marker != null && !numbered;
        List<String> caseIds = numbered ? texts(marker.valuesOf(VALUE)) : List.of();
        List<Value> written = marked ? marker.valuesOf("testRef") : List.of();
        String testRef = written.isEmpty() ? "" : written.getFirst().text();

        String refusal = null;
        if (runs.isEmpty()) {
            refusal = "no class runs it";
        } else if (testRef == null) {
            refusal = "the testRef of its @VeridgerCase is neither a text nor a constant of the same file: "
                    + written.getFirst().written();
        }
        boolean declaredRef = testRef != null && !testRef.isBlank();
        Set<String> refs = new LinkedHashSet<>();
        if (declaredRef) {
            refs.add(testRef);
        } else {
            refs.add(test.name());
            test.runners().forEach(runner -> refs.add(runner.binaryName() + "." + test.method().signature()));
        }
        String text = Objects.requireNonNull(texts.get(test.type().file()));
        String annotation = "(\"" + MigrationSource.CASE + "\")";
        int start = test.method().declaration().start();
        Edit edit = marked ? new Edit(marker.span().start(), marker.span().end(), "@" + marker.name() + annotation)
                : above(text, start, "@" + JavaTestFinder.CASE_ANNOTATION + annotation);
        return new OldTest(test.name(), keys, List.copyOf(refs), declaredRef, declared.kind, caseIds, marked, List.of(edit), refusal);
    }

    /** The key of the holder of a class that runs {@code test}, which is made or refused as the test needs it. */
    private String holder(Type top, JavaTest test, DeclaredKind declared) {
        String key = top.file().path() + "#" + top.binaryName();
        Annotation stated = finder.kindAnnotation(top);
        String kind = stated == null ? null : singleText(stated);
        String refusal = null;
        if (stated != null && kind == null) {
            refusal = "its @VeridgerKind cannot be read";
        } else if (declared.unreadable) {
            refusal = "the kind that " + test.name() + " declares is neither a text nor a constant of the same file";
        }
        String text = Objects.requireNonNull(texts.get(top.file()));
        Holder holder = new Holder(key, top.binaryName(), kind, List.of(above(text, top.start(),
                "@" + JavaTestFinder.KIND_ANNOTATION + "(\"" + MigrationSource.KIND + "\")")), refusal);
        holders.get(top.file()).merge(key, holder, (known, added) -> known.refusal() == null ? added : known);
        return key;
    }

    private static @Nullable String singleText(Annotation annotation) {
        List<Value> values = annotation.valuesOf(VALUE);
        return values.size() == 1 ? values.getFirst().text() : null;
    }

    private static List<String> texts(List<Value> values) {
        return values.stream().map(Value::text).filter(Objects::nonNull).toList();
    }

    /** The kind of the old marker nearest to the test: the one on its method, then those of the classes around it. */
    private static DeclaredKind declaredKind(JavaTest test) {
        List<Annotation> markers = new ArrayList<>();
        Annotation own = test.method().annotation(JavaTestFinder.CASE_ANNOTATION);
        if (own != null) {
            markers.add(own);
        }
        for (Type type = test.type(); type != null; type = type.outer()) {
            Annotation around = type.annotation(JavaTestFinder.CASE_ANNOTATION);
            if (around != null) {
                markers.add(around);
            }
        }
        for (Annotation marker : markers) {
            for (Value value : marker.valuesOf("kind")) {
                if (value.text() == null) {
                    return new DeclaredKind(null, true);
                }
                if (!value.text().isBlank()) {
                    return new DeclaredKind(value.text().strip(), false);
                }
            }
        }
        return new DeclaredKind(null, false);
    }

    private List<OuterMarker> outerMarkers(JavaSourceFile file) {
        List<JavaTest> ofFile = Objects.requireNonNull(tests.get(file));
        List<OuterMarker> found = new ArrayList<>();
        for (Type type : file.types()) {
            Annotation marker = type.annotation(JavaTestFinder.CASE_ANNOTATION);
            if (marker != null) {
                List<Integer> inside = new ArrayList<>();
                for (int i = 0; i < ofFile.size(); i++) {
                    if (isInside(ofFile.get(i).type(), type)) {
                        inside.add(i);
                    }
                }
                Edit removal = new Edit(marker.span().start(), marker.span().end(), "");
                found.add(new OuterMarker(type.binaryName(), List.of(removal), inside));
            }
        }
        return found;
    }

    private static boolean isInside(Type type, Type around) {
        for (Type current = type; current != null; current = current.outer()) {
            if (Objects.equals(current, around)) {
                return true;
            }
        }
        return false;
    }

    /** The edit that writes an annotation on a line of its own above the declaration that starts at {@code start}. */
    private static Edit above(String text, int start, String annotation) {
        int line = Math.max(text.lastIndexOf('\n', start - 1), text.lastIndexOf('\r', start - 1)) + 1;
        int end = line;
        while (end < start && Character.isWhitespace(text.charAt(end))) {
            end++;
        }
        return new Edit(start, start, annotation + SourceEdits.lineBreakOf(text) + text.substring(line, end));
    }

    /** The import goes behind the last one that sorts before it, or before the first one, or behind the package. */
    private Imports imports(JavaSourceFile file) {
        String lineBreak = SourceEdits.lineBreakOf(Objects.requireNonNull(texts.get(file)));
        List<Import> all = file.importStatements();
        List<Import> plain = all.stream().filter(statement -> !statement.isStatic()).toList();
        String caseName = importedName(file, JavaTestFinder.CASE_ANNOTATION);
        String kindName = importedName(file, JavaTestFinder.KIND_ANNOTATION);
        String first = "import " + PACKAGE + ".";
        String separator = ";" + lineBreak + first;
        Import before = null;
        for (Import statement : plain) {
            if (statement.name().compareTo(PACKAGE + "." + JavaTestFinder.KIND_ANNOTATION) < 0) {
                before = statement;
            }
        }
        if (before != null) {
            return new Imports(before.span().end(), lineBreak + first, separator, ";", caseName, kindName, null);
        }
        if (!plain.isEmpty()) {
            return new Imports(plain.getFirst().span().start(), first, separator, ";" + lineBreak, caseName, kindName, null);
        }
        int end = all.isEmpty() ? file.packageEnd() : all.getLast().span().end();
        if (end > 0) {
            return new Imports(end, lineBreak + lineBreak + first, separator, ";", caseName, kindName, null);
        }
        int start = file.types().isEmpty() ? 0 : file.types().getFirst().start();
        return new Imports(start, first, separator, ";" + lineBreak + lineBreak, caseName, kindName, null);
    }

    private static @Nullable String importedName(JavaSourceFile file, String name) {
        boolean known = PACKAGE.equals(file.packageName()) || file.imports().contains(PACKAGE + "." + name)
                || file.imports().contains(PACKAGE + ".*");
        return known ? null : name;
    }
}
