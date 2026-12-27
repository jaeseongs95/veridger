// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.attestation.ProductVersion;
import org.veridger.client.ClientCommand;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.Command;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.NewTarget;
import org.veridger.commandline.UsageException;
import org.veridger.domain.rule.CodeCoverage;
import org.veridger.testformat.CoverageReports;
import org.veridger.testformat.IngestFormatException;
import org.veridger.testformat.IngestProblem;
import org.veridger.testformat.JUnitXmlReader;
import org.veridger.testformat.TestFileSyntax;
import org.veridger.testformat.TestNdjsonReader;
import org.veridger.testformat.TestRecord;
import org.veridger.testformat.XmlCaseMerger;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code tests-coverage <report-or-glob>... --commit=<sha> [--results=<file> --out=<file>]}: adds up the coverage reports of the
 * modules and languages of a project ({@link CoverageReports}) and prints how many lines and branches there are and ran. With
 * {@code --results} it writes that file of results, or the JUnit XML file, to {@code --out} with one line more that carries the
 * numbers and the commit, so the coverage reaches the server with the run whose tests it comes from. The numbers alone are
 * written: no source, no name of a file. A report that breaks its format is refused with its line, and nothing is written.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class TestsCoverageCommand implements Command {

    static final String COMMIT = "commit";
    static final String RESULTS = "results";
    static final String OUT = "out";
    private static final String TOOL = "ledger-cli tests-coverage";

    private final JsonMapper json;

    @Override
    public ClientCommand name() {
        return ClientCommand.TESTS_COVERAGE;
    }

    @Override
    public Set<String> options() {
        return Set.of(COMMIT, RESULTS, OUT);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments, CommandCall call) {
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        String commit = CliOptions.required(arguments, COMMIT);
        if (!CodeCoverage.COMMIT.matcher(commit).matches()) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        Placement placement = placement(arguments, call);
        List<Path> reports = TestFileSet.expand(call, operands);

        CoverageReports measured = new CoverageReports();
        for (Path report : reports) {
            read(report, call.messages(), () -> TestFileSet.readContent(report, content -> measured.add(content, name -> placed(report, name))));
        }
        CodeCoverage coverage = total(measured, commit, reports.getFirst(), call.messages());
        if (placement != null) {
            write(placement.target(), call.input(placement.results(), ClientErrorCode.TESTS_NO_FILES), coverage, call.messages());
        }
        call.output().info(json.writeValueAsString(new Summary(reports.size(), measured.files(), commit,
                coverage.lines().total(), coverage.lines().covered(), coverage.branches().total(), coverage.branches().covered(),
                placement == null ? null : placement.target().toString())));
    }

    /** The result file to copy with the coverage and the new file to write: both options or neither. */
    private record Placement(String results, Path target) {
    }

    private static @Nullable Placement placement(ApplicationArguments arguments, CommandCall call) {
        String results = CliOptions.valueOrNull(arguments, RESULTS);
        String out = CliOptions.valueOrNull(arguments, OUT);
        if (results == null && out == null) {
            return null;
        }
        if (results == null || out == null) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        return new Placement(results, NewTarget.checked(call, out));
    }

    /**
     * A source file that lcov names relative to the folder in which the tests ran: the file of that name in the nearest folder
     * above the report that has one, so {@code src/index.js} of two packages are two files. Without such a file it is the name.
     */
    private static String placed(Path report, String name) {
        Path source;
        try {
            source = Path.of(name);
        } catch (InvalidPathException noPath) {
            return name;
        }
        if (source.getRoot() != null) {
            return name;
        }
        for (Path folder = report.toAbsolutePath().getParent(); folder != null; folder = folder.getParent()) {
            Path candidate = folder.resolve(source).normalize();
            if (Files.isRegularFile(candidate)) {
                return candidate.toString();
            }
        }
        return name;
    }

    private static CodeCoverage total(CoverageReports measured, String commit, Path first, CliMessages messages) {
        try {
            return measured.total(commit);
        } catch (IngestFormatException nothing) {
            throw refused(first, messages, nothing.problem(), nothing.line(), nothing);
        }
    }

    private static void write(Path target, Path file, CodeCoverage coverage, CliMessages messages) {
        List<TestRecord> records = new ArrayList<>();
        read(file, messages, () -> TestFileSet.readPlain(file, opened -> {
            if (opened.syntax() == TestFileSyntax.JUNIT_XML) {
                XmlCaseMerger merger = new XmlCaseMerger();
                merger.startFile();
                JUnitXmlReader.read(opened.content(), merger::add);
                records.add(new TestRecord.Header(TOOL, ProductVersion.current().text(), TestsConvertCommand.DEFAULT_SUITE, null, 1));
                records.addAll(merger.results());
            } else {
                TestNdjsonReader.read(opened.content(), found -> {
                    switch (found) {
                        case TestRecord.Header header -> records.add(header);
                        case TestRecord.ResultLine result -> records.add(result);
                        case TestRecord.TestLine test -> throw new IngestFormatException(IngestProblem.NOT_RESULTS, test.line());
                        case TestRecord.CoverageLine there ->
                            throw new IngestFormatException(IngestProblem.COVERAGE_TWICE, there.line());
                    }
                });
            }
            if (records.size() < 2) {
                throw new IngestFormatException(IngestProblem.NO_RESULTS, 0);
            }
        }));
        records.add(new TestRecord.CoverageLine(coverage, records.size() + 1L));
        TestsScanCommand.writeRecords(target, (TestRecord.Header) records.getFirst(), records.subList(1, records.size()));
    }

    /** One read of a file. */
    @FunctionalInterface
    private interface Reading {
        void run() throws IOException;
    }

    /** Reads a file; one that is refused stops the command with its problem and line. */
    private static void read(Path file, CliMessages messages, Reading reading) {
        try {
            reading.run();
        } catch (IngestFormatException refused) {
            throw refused(file, messages, refused.problem(), refused.line(), refused);
        } catch (IOException unreadable) {
            throw refused(file, messages, IngestProblem.UNREADABLE, 0, unreadable);
        }
    }

    private static FailureException refused(Path file, CliMessages messages, IngestProblem problem, long line, Throwable cause) {
        return new FailureException(ClientErrorCode.TESTS_FILE_INVALID, cause, file.toString(),
                messages.get(TestsConvertCommand.problemKey(problem)), Long.toString(line));
    }

    /**
     * What the command prints: how many reports were read and how many source files they measure, the numbers, and the file
     * written, if any.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Summary(int reports, int sources, String commit, long linesTotal, long linesCovered, long branchesTotal,
            long branchesCovered, @Nullable String out) {
    }
}
