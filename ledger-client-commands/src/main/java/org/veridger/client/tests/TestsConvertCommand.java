// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import java.util.function.Supplier;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.IOException;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.attestation.ProductVersion;
import org.veridger.client.ClientCommand;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.NewTarget;
import org.veridger.commandline.UsageException;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestResultPart;
import org.veridger.testformat.IngestFormatException;
import org.veridger.testformat.IngestProblem;
import org.veridger.testformat.JUnitXmlReader;
import org.veridger.testformat.TestFileSyntax;
import org.veridger.testformat.TestRecord;
import org.veridger.testformat.TestRecord.ResultLine;
import org.veridger.testformat.XmlCaseMerger;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code tests-convert <file-or-glob>... [--out=<file>] [--suite=<name>] [--variant=<name>]}: reads JUnit XML files (Maven
 * Surefire, Gradle, jest-junit, the JUnit reporter of Vitest, pytest {@code --junitxml}), plain or gzip, and writes them as one
 * file of the Veridger test manifest v3: a header and one result line for each test case number, which a {@code testcase} carries
 * in the property {@code veridger.case_id}. A test without the property has no test case to give a result, so it is counted and
 * left out. It writes no test line: a JUnit XML file states no kind of a test, so the tests come from {@code tests-scan} and the
 * adapters. A retry that the reporter records becomes PASS with {@code flaky} and the attempts. It works on
 * this machine only: no server, no database and no project, since a file never names the project. Without {@code --out} it
 * writes nothing and only prints the counts and the first test case numbers. A file that breaks a limit is
 * refused with its line, and nothing is written.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class TestsConvertCommand implements LedgerCommand {

    static final String OUT = "out";
    static final String SUITE = "suite";
    static final String VARIANT = "variant";

    static final String TOOL = "ledger-cli tests-convert";
    /** The suite of results that no option names: a JUnit XML file does not tell the framework. */
    static final String DEFAULT_SUITE = "junit";
    private static final int PREVIEW_CASES = 5;

    private final JsonMapper json;
    private final Supplier<XmlCaseMerger> mergers;

    @Override
    public ClientCommand name() {
        return ClientCommand.TESTS_CONVERT;
    }

    @Override
    public Set<String> options() {
        return Set.of(OUT, SUITE, VARIANT);
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        String outOption = CliOptions.valueOrNull(context, OUT);
        Path target = outOption == null ? null : NewTarget.checked(call, outOption);
        String suite = Objects.requireNonNullElse(TestsScanCommand.label(context, SUITE), DEFAULT_SUITE);
        String variant = TestsScanCommand.label(context, VARIANT);
        List<Path> files = TestFileSet.expand(call, operands);

        XmlCaseMerger merger = mergers.get();
        for (Path file : files) {
            read(file, merger, call.messages());
        }
        if (target != null) {
            if (merger.size() == 0) {
                throw new FailureException(ClientErrorCode.TESTS_FILE_INVALID, files.getFirst().toString(),
                        call.messages().get(problemKey(IngestProblem.NO_RESULTS)), "0");
            }
            write(target, suite, variant, merger.results());
        }
        call.output().info(json.writeValueAsString(summary(files.size(), merger, target)));
    }

    /** Reads one JUnit XML file into {@code merger}; a file that is refused stops the command with its problem and line. */
    static void read(Path file, XmlCaseMerger merger, CliMessages messages) {
        merger.startFile();
        try {
            TestFileSet.readPlain(file, opened -> {
                if (opened.syntax() != TestFileSyntax.JUNIT_XML) {
                    throw new FailureException(ClientErrorCode.TESTS_FILE_INVALID, file.toString(),
                            messages.get("tests.problem.NOT_XML"), "1");
                }
                JUnitXmlReader.read(opened.content(), merger::add);
            });
        } catch (IngestFormatException refused) {
            throw new FailureException(ClientErrorCode.TESTS_FILE_INVALID, refused, file.toString(),
                    messages.get(problemKey(refused.problem())), Long.toString(refused.line()));
        } catch (IOException unreadable) {
            throw new FailureException(ClientErrorCode.TESTS_FILE_INVALID, unreadable, file.toString(),
                    messages.get(problemKey(IngestProblem.UNREADABLE)), "0");
        }
    }

    /** Explicit message key for each {@link IngestProblem} so bundle references stay statically visible. */
    static String problemKey(IngestProblem problem) {
        return switch (problem) {
            case TOO_LARGE -> "tests.problem.TOO_LARGE";
            case EXPANDS_TOO_MUCH -> "tests.problem.EXPANDS_TOO_MUCH";
            case UNKNOWN_SYNTAX -> "tests.problem.UNKNOWN_SYNTAX";
            case DOCTYPE -> "tests.problem.DOCTYPE";
            case MALFORMED_XML -> "tests.problem.MALFORMED_XML";
            case TOO_DEEP -> "tests.problem.TOO_DEEP";
            case NOT_JUNIT -> "tests.problem.NOT_JUNIT";
            case BAD_ENCODING -> "tests.problem.BAD_ENCODING";
            case LINE_TOO_LONG -> "tests.problem.LINE_TOO_LONG";
            case BAD_JSON -> "tests.problem.BAD_JSON";
            case JSON_LIMIT -> "tests.problem.JSON_LIMIT";
            case DUPLICATE_FIELD -> "tests.problem.DUPLICATE_FIELD";
            case NO_FORMAT_VERSION -> "tests.problem.NO_FORMAT_VERSION";
            case UNKNOWN_FORMAT_VERSION -> "tests.problem.UNKNOWN_FORMAT_VERSION";
            case NO_HEADER -> "tests.problem.NO_HEADER";
            case HEADER_TWICE -> "tests.problem.HEADER_TWICE";
            case COVERAGE_TWICE -> "tests.problem.COVERAGE_TWICE";
            case NOT_COVERAGE -> "tests.problem.NOT_COVERAGE";
            case BAD_COVERAGE -> "tests.problem.BAD_COVERAGE";
            case NO_LINES -> "tests.problem.NO_LINES";
            case UNKNOWN_KIND -> "tests.problem.UNKNOWN_KIND";
            case PROJECT_FIELD -> "tests.problem.PROJECT_FIELD";
            case BAD_FIELD -> "tests.problem.BAD_FIELD";
            case BAD_KEY -> "tests.problem.BAD_KEY";
            case KEY_TWICE -> "tests.problem.KEY_TWICE";
            case KIND_MISMATCH -> "tests.problem.KIND_MISMATCH";
            case UNREADABLE -> "tests.problem.UNREADABLE";
            case WRONG_FORMAT -> "tests.problem.WRONG_FORMAT";
            case NOT_RESULTS -> "tests.problem.NOT_RESULTS";
            case NO_RESULTS -> "tests.problem.NO_RESULTS";
            case NOT_MANIFEST -> "tests.problem.NOT_MANIFEST";
            case NO_CASES -> "tests.problem.NO_CASES";
            case NOT_IN_PLAN -> "tests.problem.NOT_IN_PLAN";
            case HASH_MISMATCH -> "tests.problem.HASH_MISMATCH";
        };
    }

    /** Writes the results of a suite, all of them run in the environment {@code variant} when the caller names one. */
    static void write(Path target, String suite, @Nullable String variant, List<ResultLine> results) {
        // a part keeps its environment in memory, and the header of the file names the one of all parts
        List<ResultLine> lines = results.stream()
                .map(line -> new ResultLine(line.caseId(), inVariant(line.result(), variant), line.line())).toList();
        TestsScanCommand.writeRecords(target,
                new TestRecord.Header(TOOL, ProductVersion.current().text(), suite, variant, 1), lines);
    }

    private static TestCaseResult inVariant(TestCaseResult result, @Nullable String variant) {
        List<TestResultPart> parts = result.parts().stream().map(part -> new TestResultPart(variant, part.name(), part.outcome(),
                part.flaky(), part.durationMs(), part.message())).toList();
        return new TestCaseResult(result.outcome(), result.flaky(), result.attempts(), result.durationMs(), result.message(),
                result.partCount(), parts);
    }

    private static Summary summary(int files, XmlCaseMerger merger, @Nullable Path target) {
        List<ResultLine> results = merger.results();
        Map<TestOutcome, Integer> outcomes = new EnumMap<>(TestOutcome.class);
        int flaky = 0;
        for (TestCaseResult result : results.stream().map(ResultLine::result).toList()) {
            outcomes.merge(result.outcome(), 1, Integer::sum);
            flaky += result.flaky() ? 1 : 0;
        }
        List<String> preview = results.stream().limit(PREVIEW_CASES).map(ResultLine::caseId).toList();
        return new Summary(files, merger.tests(), merger.unnumbered(), results.size(),
                outcomes.getOrDefault(TestOutcome.PASS, 0), outcomes.getOrDefault(TestOutcome.FAIL, 0),
                outcomes.getOrDefault(TestOutcome.ERROR, 0), outcomes.getOrDefault(TestOutcome.SKIP, 0), flaky, preview,
                target == null ? null : target.toString());
    }

    /**
     * What the command prints: how many files and tests were read, how many of the tests carry no test case number, how many test
     * cases have a result and which, the first numbers, and the file written, if any.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Summary(int files, int tests, int unnumbered, int cases, int pass, int fail, int error, int skip, int flaky,
            List<String> firstCases, @Nullable String out) {
    }
}
