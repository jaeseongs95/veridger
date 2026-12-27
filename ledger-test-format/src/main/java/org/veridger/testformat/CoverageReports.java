// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testformat;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import org.veridger.domain.rule.CodeCoverage;

/**
 * Adds up the coverage reports of a project, of several modules and languages: JaCoCo XML, the XML of coverage.py (Cobertura) and
 * lcov, told apart by their content. A line that several reports measure counts once, and it ran when it ran in one of them, so the
 * reports of unit and integration tests of one module can be given together. A report names the branches of a line only in lcov;
 * of the others the report that ran the most of them counts.
 *
 * <p>Only numbers are kept: the names of the files tell the lines apart here and go nowhere.
 */
public final class CoverageReports {

    /** The byte order mark of UTF-8. */
    private static final byte[] BYTE_ORDER_MARK = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    private final Map<String, Map<Integer, Line>> files = new HashMap<>();

    /** One line of a source file. */
    private static final class Line {

        private boolean ran;
        private long branches;
        private long branchesRan;
        /** The branches with a name and whether each ran. */
        private final Map<String, Boolean> named = new TreeMap<>();

        long total() {
            return Math.max(branches, named.size());
        }

        long covered() {
            return Math.max(branchesRan, named.values().stream().filter(Boolean.TRUE::equals).count());
        }
    }

    /**
     * Reads one report.
     *
     * @param content the report, decompressed and bounded ({@link TestFileInput#content})
     * @param place   what a source file that the report names relative to a folder it does not name is called, so that the same
     *                names of two packages stay apart
     * @throws IngestFormatException when it is no such report or breaks its format, with the line
     */
    public void add(InputStream content, UnaryOperator<String> place) throws IOException {
        content.mark(BYTE_ORDER_MARK.length + 1);
        byte[] head = content.readNBytes(BYTE_ORDER_MARK.length + 1);
        content.reset();
        // XML and lcov may both begin with a byte order mark, which their readers pass over: what follows it tells them apart
        int first = Arrays.mismatch(head, BYTE_ORDER_MARK) == BYTE_ORDER_MARK.length ? BYTE_ORDER_MARK.length : 0;
        if (head.length > first && head[first] == '<') {
            CoverageXmlReader.read(content, this);
        } else {
            LcovReader.read(content, place, this);
        }
    }

    /** One measured line of {@code file}; the line stands in several reports as one. */
    void line(String file, int number, boolean ran) {
        Line line = at(file, number);
        line.ran |= ran;
    }

    /** How many branches of the line there are and ran, where the report gives them no names. */
    void branches(String file, int number, long total, long ran) {
        Line line = at(file, number);
        line.branches = Math.max(line.branches, total);
        line.branchesRan = Math.max(line.branchesRan, ran);
    }

    /** One branch of the line, by its name in the report. */
    void branch(String file, int number, String name, boolean ran) {
        at(file, number).named.merge(name, ran, Boolean::logicalOr);
    }

    private Line at(String file, int number) {
        return files.computeIfAbsent(file, _ -> new HashMap<>()).computeIfAbsent(number, _ -> new Line());
    }

    /** How many source files have a measured line. */
    public int files() {
        return files.size();
    }

    /** The numbers of all reports together, of the sources of {@code commit}. */
    public CodeCoverage total(String commit) {
        long lines = 0;
        long linesRan = 0;
        long branches = 0;
        long branchesRan = 0;
        for (Map<Integer, Line> file : files.values()) {
            for (Line line : file.values()) {
                lines++;
                linesRan += line.ran ? 1 : 0;
                branches += line.total();
                branchesRan += line.covered();
            }
        }
        if (lines == 0) {
            throw new IngestFormatException(IngestProblem.NO_LINES, 0);
        }
        return new CodeCoverage(commit, new CodeCoverage.Part(lines, linesRan), new CodeCoverage.Part(branches, branchesRan));
    }
}
