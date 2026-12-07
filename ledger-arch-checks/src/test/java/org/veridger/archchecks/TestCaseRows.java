// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.veridger.testing.CodingScan;

/**
 * The check of docs/testing/TEST_CASES.md against the tests (I-0130, section 1.7 of the catalogue). The rows of the
 * catalogue and the labels of the tests (the text of {@code @DisplayName}, the {@code name} of a parameterized test and the
 * label of a {@code Rule}) are read here; the ids of the two sides are compared. Comments and the content of string
 * literals are handled by {@link CodingScan}, so an id in a comment or in a plain string carries nothing.
 */
final class TestCaseRows {

    /**
     * One case id: letters, then parts joined by hyphens. The last part is a number with an optional letter ({@code SVC-GATE-21},
     * {@code ARC-PRN-06b}) or capital letters and a number ({@code MCR-H07}, {@code R9-D0065}); an id may end in one more hyphen and
     * capital letters that no letter or digit follows ({@code R9-D0095-C}, {@code AB-0006-RACE}).
     */
    private static final String ID = "[A-Z][A-Z0-9]*(?:-[A-Za-z0-9]+)*-[A-Z]*\\d+[A-Za-z]?(?:-[A-Z]+(?![A-Za-z0-9]))?";
    private static final String NUMBER = "\\d{1,6}";
    private static final Pattern PLAIN_ID = Pattern.compile(ID);
    /** A row id, with a note after it in brackets or in parentheses ({@code SCH-004 [run on PostgreSQL, see 1.4a]}). */
    private static final Pattern ROW_ID = Pattern.compile("(" + ID + ")(?: [\\[(][^\\])]*[\\])])?");
    private static final Pattern ROW_RANGE = Pattern.compile("(" + ID + ") (?:\\.\\.|to) (" + ID + "|" + NUMBER + ")");
    private static final Pattern RANGE_SEPARATOR = Pattern.compile("\\s*+(?:\\.\\.|to)\\s*+");
    private static final Pattern PLAIN_NUMBER = Pattern.compile(NUMBER);
    /**
     * A slash list in a label: {@code A-01/02/03}. A start right after a capital letter is refused: an id that starts there is
     * also read from the first letter of the run, and that one is found first, so no match is lost and a long run of capitals is
     * not scanned again from every letter in it.
     */
    private static final Pattern TEXT_SLASH = Pattern.compile(
            "(?<![A-Z])(" + ID + ")((?:/" + NUMBER + "[A-Za-z]?)+)");
    private static final Pattern SLASH_PART = Pattern.compile("/(" + NUMBER + ")");
    private static final Pattern LOWER_PREFIX = Pattern.compile("^([A-Za-z]+)(\\d+[a-z]?)_");
    private static final Pattern PREFIX_NUMBER = Pattern.compile("(.*-)(" + NUMBER + ")([A-Za-z]?)");
    private static final Pattern PREFIX_ONLY = Pattern.compile("(.*-)(" + NUMBER + ").*");
    /** The blanks of a separator are taken possessively: an item starts with no blank, so nothing is given back. */
    private static final String SEPARATOR = "\\s*+(?:\\.\\.|/|&|,)\\s*+|\\s++(?:and|to)\\s++";
    private static final String ITEM = ID + "|" + NUMBER + "[A-Za-z]?";
    private static final Pattern LEADING = Pattern.compile(
            "^\\s*(" + ID + ")((?:(?:" + SEPARATOR + ")(?:" + ITEM + "))*)");
    private static final Pattern SEPARATOR_TOKEN = Pattern.compile(SEPARATOR);
    private static final Pattern ITEM_TOKEN = Pattern.compile(ITEM);
    /** A status mark at the very start of the third cell of a row (section 1.7). */
    private static final Pattern MARK = Pattern.compile(
            "^\\*\\*(?:removed by [^*]+|superseded by ([^*]+)|not JUnit \\([^*]+\\)):\\*\\*");
    private static final Pattern LITERAL = Pattern.compile("\"\"");
    private static final Pattern DISPLAY_NAME = Pattern.compile("@(?:org\\.junit\\.jupiter\\.api\\.)?DisplayName\\s*\\(");
    private static final Pattern PARAMETERIZED = Pattern.compile(
            "@(?:org\\.junit\\.jupiter\\.params\\.)?(?:Parameterized|Repeated)Test\\s*\\(");
    private static final Pattern RULE = Pattern.compile("\\bRule\\s*\\(");
    private static final String LITERALS = "(\"\"(?:\\s*\\+\\s*\"\")*)";
    private static final Pattern NAME_ATTRIBUTE = Pattern.compile("\\bname\\s*=\\s*" + LITERALS);
    private static final Pattern FIRST_LITERALS = Pattern.compile("\\s*" + LITERALS);
    /** A {@code /src/<name>/} whose name has "test" in it, as {@code /src/test/} or {@code /src/serverTest/}. */
    private static final Pattern TEST_SOURCE_SET = Pattern.compile("(?i)/src/(?=[^/]*test)[^/]*+/");
    private static final Pattern JAVA_FILE = Pattern.compile("(?i)\\.java\\z");
    private static final Set<String> HEADER_FIRST_CELLS = Set.of("ID", "Old", "Old IDs");
    private static final Set<String> SKIPPED_DIRECTORIES = Set.of(".git", ".gradle", ".idea", "build", "node_modules");

    private TestCaseRows() {
    }

    /** The problems of one run; every list is empty when the catalogue and the tests agree. */
    record Result(
            List<String> rowsWithoutTest,
            List<String> testIdsWithoutRow,
            List<String> duplicateRows,
            List<String> supersededWithoutRow) {

        boolean isClean() {
            return rowsWithoutTest.isEmpty() && testIdsWithoutRow.isEmpty() && duplicateRows.isEmpty()
                    && supersededWithoutRow.isEmpty();
        }
    }

    /** Every Java file of a test source set (a directory under {@code src} whose name has "test" in it) below the root. */
    static List<Path> testSources(Path root) {
        List<Path> files = new ArrayList<>();
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                    boolean skipped = !Objects.equals(dir, root) && SKIPPED_DIRECTORIES.contains(dir.getFileName().toString());
                    return skipped ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    String relative = root.relativize(file).toString().replace('\\', '/');
                    if (isTestSource("/" + relative)) {
                        files.add(file);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        files.sort(null);
        return files;
    }

    /**
     * Whether a path that starts with a slash is a Java file below a test source set: some {@code /src/<name>/} whose name has
     * "test" in it, and the path ends in {@code .java}. The two are asked one after the other, so that no pattern has to read the
     * path twice with a quantifier in front of each; a path that ends in {@code .java} has a slash after the directory, because
     * the ending holds no slash. The former single pattern did not match a path with a line break in it, because its dots do
     * not; a file tree has no such path, and this is the one difference of the two.
     */
    static boolean isTestSource(String path) {
        return TEST_SOURCE_SET.matcher(path).find() && JAVA_FILE.matcher(path).find();
    }

    static Result check(Path catalogue, List<Path> sources) {
        Map<String, Integer> rowLines = new LinkedHashMap<>();
        Set<String> duplicates = new TreeSet<>();
        Set<String> marked = new HashSet<>();
        Set<String> inRanges = new HashSet<>();
        Map<String, List<String>> supersedes = new LinkedHashMap<>();
        Set<String> listed = new HashSet<>();
        readRows(catalogue, rowLines, duplicates, marked, inRanges, supersedes, listed);

        Set<String> carried = new HashSet<>();
        Set<String> leadingWithoutRow = new TreeSet<>();
        for (Path source : sources) {
            for (String label : labels(source)) {
                carried.addAll(allIds(label));
                for (String id : leadingIds(label)) {
                    if (!rowLines.containsKey(id) && !inRanges.contains(id) && !listed.contains(id)) {
                        leadingWithoutRow.add(id + " (" + source.getFileName() + ")");
                    }
                }
            }
        }

        List<String> withoutTest = new ArrayList<>();
        rowLines.forEach((id, line) -> {
            if (!carried.contains(id) && !inRanges.contains(id) && !marked.contains(id)) {
                withoutTest.add(id + " (line " + line + ")");
            }
        });
        List<String> missingTargets = new ArrayList<>();
        supersedes.forEach((id, targets) -> {
            for (String target : targets) {
                if (!rowLines.containsKey(target) && !inRanges.contains(target)) {
                    missingTargets.add(id + " -> " + target);
                }
            }
        });
        return new Result(withoutTest, List.copyOf(leadingWithoutRow), List.copyOf(duplicates), missingTargets);
    }

    private static void readRows(Path catalogue, Map<String, Integer> rowLines, Set<String> duplicates,
            Set<String> marked, Set<String> inRanges, Map<String, List<String>> supersedes, Set<String> listed) {
        List<String> lines;
        try {
            lines = Files.readAllLines(catalogue);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        boolean caseTable = false;
        boolean idTable = false;
        boolean oldTable = false;
        for (int index = 0; index < lines.size(); index++) {
            String line = lines.get(index);
            if (line.startsWith("#")) {
                caseTable = false;
                idTable = false;
                oldTable = false;
                continue;
            }
            if (!line.startsWith("|")) {
                continue;
            }
            List<String> cells = cells(line);
            if (HEADER_FIRST_CELLS.contains(cells.get(0))) {
                idTable = Objects.equals(cells.get(0), "ID");
                oldTable = !idTable;
                caseTable = idTable && cells.size() > 1
                        && (Objects.equals(cells.get(1), "Level") || Objects.equals(cells.get(1), "Type"));
                continue;
            }
            if (oldTable) {
                listed.addAll(allIds(cells.get(0)));
                continue;
            }
            if (!caseTable) {
                Matcher known = idTable ? ROW_ID.matcher(cells.get(0)) : null;
                if (known != null && known.matches()) {
                    listed.add(known.group(1));
                }
                continue;
            }
            Matcher range = ROW_RANGE.matcher(cells.get(0));
            if (range.matches()) {
                inRanges.addAll(expand(range.group(1), range.group(2)));
                continue;
            }
            Matcher row = ROW_ID.matcher(cells.get(0));
            if (!row.matches()) {
                continue;
            }
            String id = row.group(1);
            if (rowLines.putIfAbsent(id, index + 1) != null) {
                duplicates.add(id);
            }
            Matcher mark = cells.size() > 2 ? MARK.matcher(cells.get(2)) : null;
            if (mark != null && mark.find()) {
                marked.add(id);
                if (mark.group(1) != null) {
                    List<String> targets = new ArrayList<>();
                    Matcher target = PLAIN_ID.matcher(mark.group(1));
                    while (target.find()) {
                        targets.add(target.group());
                    }
                    supersedes.put(id, targets);
                }
            }
        }
    }

    private static List<String> cells(String line) {
        String body = line.strip();
        if (body.startsWith("|")) {
            body = body.substring(1);
        }
        if (body.endsWith("|")) {
            body = body.substring(0, body.length() - 1);
        }
        List<String> cells = new ArrayList<>();
        for (String cell : body.split(" \\| ", -1)) {
            cells.add(cell.strip());
        }
        return cells;
    }

    /** The ids of a range: {@code A-01} to {@code A-09}, or {@code A-01} to {@code 09} when the end is only a number. */
    static List<String> expand(String from, String to) {
        Matcher low = PREFIX_NUMBER.matcher(from);
        if (!low.matches()) {
            return List.of();
        }
        String prefix = low.group(1);
        int first = Integer.parseInt(low.group(2));
        int width = low.group(2).length();
        int last;
        if (to.matches(NUMBER)) {
            last = Integer.parseInt(to);
        } else {
            Matcher end = PREFIX_ONLY.matcher(to);
            if (!end.matches() || !Objects.equals(end.group(1), prefix)) {
                return List.of();
            }
            last = Integer.parseInt(end.group(2));
        }
        List<String> ids = new ArrayList<>();
        for (int number = first; number <= Math.min(last, first + 300); number++) {
            ids.add(prefix + padded(number, width));
        }
        return ids;
    }

    private static String padded(int number, int width) {
        String digits = String.valueOf(number);
        return "0".repeat(Math.max(0, width - digits.length())) + digits;
    }

    /** Every id that a label carries: written out, inside a range, in a slash list, or as the lower-case prefix of the label. */
    static Set<String> allIds(String label) {
        Set<String> ids = new LinkedHashSet<>();
        Matcher plain = PLAIN_ID.matcher(label);
        while (plain.find()) {
            String id = plain.group();
            ids.add(id);
            int after = plain.end();
            boolean handled = false;
            if (id.endsWith("t") && after < label.length() && label.charAt(after) == 'o') {
                String trimmed = id.substring(0, id.length() - 1);
                if (PLAIN_ID.matcher(trimmed).matches()) {
                    handled = addRangeIfPresent(label, trimmed, after - 1, ids);
                }
            }
            if (!handled) {
                addRangeIfPresent(label, id, after, ids);
            }
        }
        Matcher slash = TEXT_SLASH.matcher(label);
        while (slash.find()) {
            Matcher base = PREFIX_ONLY.matcher(slash.group(1));
            if (base.matches()) {
                Matcher part = SLASH_PART.matcher(slash.group(2));
                while (part.find()) {
                    ids.add(base.group(1) + padded(Integer.parseInt(part.group(1)), base.group(2).length()));
                }
            }
        }
        Matcher lower = LOWER_PREFIX.matcher(label);
        if (lower.find()) {
            ids.add(lower.group(1).toUpperCase(Locale.ROOT) + "-" + lower.group(2));
        }
        return ids;
    }

    private static boolean addRangeIfPresent(String label, String startId, int offset, Set<String> ids) {
        Matcher sep = RANGE_SEPARATOR.matcher(label);
        sep.region(offset, label.length());
        if (!sep.lookingAt()) {
            return false;
        }
        Matcher endId = PLAIN_ID.matcher(label);
        endId.region(sep.end(), label.length());
        if (endId.lookingAt()) {
            ids.addAll(expand(startId, endId.group()));
            return true;
        }
        Matcher endNum = PLAIN_NUMBER.matcher(label);
        endNum.region(sep.end(), label.length());
        if (endNum.lookingAt()) {
            ids.addAll(expand(startId, endNum.group()));
            return true;
        }
        return false;
    }

    /** The ids that a label starts with: the first id and the ones joined to it by a range, a slash, "&amp;", a comma or "and". */
    static List<String> leadingIds(String label) {
        Matcher lead = LEADING.matcher(label);
        if (!lead.find()) {
            return List.of();
        }
        List<String> ids = new ArrayList<>();
        ids.add(lead.group(1));
        String previous = lead.group(1);
        String tail = lead.group(2);
        int pos = 0;
        while (pos < tail.length()) {
            Matcher sep = SEPARATOR_TOKEN.matcher(tail);
            sep.region(pos, tail.length());
            if (!sep.lookingAt()) {
                break;
            }
            Matcher itemMatcher = ITEM_TOKEN.matcher(tail);
            itemMatcher.region(sep.end(), tail.length());
            if (!itemMatcher.lookingAt()) {
                break;
            }
            String separator = sep.group().strip();
            String item = itemMatcher.group();
            pos = itemMatcher.end();
            boolean numberOnly = item.matches(NUMBER + "[A-Za-z]?");
            boolean ranged = Objects.equals(separator, "..") || Objects.equals(separator, "to");
            if (ranged) {
                ids.addAll(expand(previous, item));
                if (!numberOnly) {
                    previous = item;
                }
            } else if (numberOnly) {
                Matcher base = PREFIX_ONLY.matcher(previous);
                if (Objects.equals(separator, "/") && base.matches() && item.matches(NUMBER)) {
                    previous = base.group(1) + padded(Integer.parseInt(item), base.group(2).length());
                    ids.add(previous);
                }
            } else {
                ids.add(item);
                previous = item;
            }
        }
        return ids;
    }

    /** The text of every DisplayName, every parameterized name and every Rule label of a source, comments excluded. */
    private static List<String> labels(Path source) {
        String stripped = CodingScan.strip(source);
        List<String> literals = CodingScan.stringLiterals(source);
        List<Integer> starts = new ArrayList<>();
        Matcher literal = LITERAL.matcher(stripped);
        while (literal.find()) {
            starts.add(literal.start());
        }
        if (starts.size() != literals.size()) {
            throw new IllegalStateException(source + ": the string literals of the scan do not line up with the source");
        }
        List<String> labels = new ArrayList<>();
        Matcher displayName = DISPLAY_NAME.matcher(stripped);
        while (displayName.find()) {
            int open = displayName.end();
            labels.add(joined(literals, starts, open, closing(stripped, open)));
        }
        Matcher parameterized = PARAMETERIZED.matcher(stripped);
        while (parameterized.find()) {
            int open = parameterized.end();
            Matcher name = NAME_ATTRIBUTE.matcher(stripped);
            name.region(open, closing(stripped, open));
            if (name.find()) {
                labels.add(joined(literals, starts, name.start(1), name.end(1)));
            }
        }
        Matcher rule = RULE.matcher(stripped);
        while (rule.find()) {
            int open = rule.end();
            Matcher first = FIRST_LITERALS.matcher(stripped);
            first.region(open, closing(stripped, open));
            if (first.lookingAt()) {
                labels.add(joined(literals, starts, first.start(1), first.end(1)));
            }
        }
        return labels;
    }

    /** The index of the parenthesis that closes the one before {@code open}; the literals of the text are blanked, so none hides one. */
    private static int closing(String text, int open) {
        int depth = 1;
        int position = open;
        while (position < text.length() && depth > 0) {
            char current = text.charAt(position);
            if (current == '(') {
                depth++;
            } else if (current == ')') {
                depth--;
            }
            position++;
        }
        return position - 1;
    }

    private static String joined(List<String> literals, List<Integer> starts, int from, int to) {
        List<String> parts = new ArrayList<>();
        for (int index = 0; index < starts.size(); index++) {
            if (starts.get(index) >= from && starts.get(index) < to) {
                parts.add(literals.get(index));
            }
        }
        return String.join("", parts);
    }
}
