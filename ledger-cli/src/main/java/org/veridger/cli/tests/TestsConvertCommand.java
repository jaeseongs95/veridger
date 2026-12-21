// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.application.tests.ingest.IngestFormatException;
import org.veridger.application.tests.ingest.IngestProblem;
import org.veridger.application.tests.ingest.JUnitXmlReader;
import org.veridger.application.tests.ingest.TestFileInput;
import org.veridger.application.tests.ingest.TestFileSyntax;
import org.veridger.application.tests.ingest.TestNdjsonWriter;
import org.veridger.application.tests.ingest.TestRecord;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;
import org.veridger.application.tests.ingest.XmlCaseMerger;
import org.veridger.attestation.ProductVersion;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOptions;
import org.veridger.cli.CliOutput;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.TemporaryFile;
import org.veridger.cli.UsageException;
import org.veridger.domain.rule.TestOutcome;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code tests-convert <file-or-glob>... [--out=<file>]}: reads JUnit XML files (Maven Surefire, Gradle, jest-junit, the
 * junit reporter of Vitest, pytest {@code --junitxml}), plain or gzip, and writes them as one file of the Veridger test
 * manifest v2: a header and one result line for each {@code test_ref}. It writes no case: a JUnit XML file names neither
 * the source file nor the parameters of a test, so the catalog comes from {@code tests-scan} and the adapters, which see
 * them. A retry that the reporter records becomes PASS with {@code flaky} and the attempts. It works on
 * this machine only: no server, no database and no project, since a file never names the project. Without {@code --out} it
 * writes nothing and only prints the counts and the first {@code test_ref} values. A file that breaks a limit is
 * refused with its line, and nothing is written.
 */
@Component
public class TestsConvertCommand implements Command {

    static final String OUT = "out";

    static final String TOOL = "ledger-cli tests-convert";
    private static final int PREVIEW_KEYS = 5;

    private final JsonMapper json;
    private final CliOutput output;
    private final CliMessages messages;

    TestsConvertCommand(JsonMapper json, CliOutput output, CliMessages messages) {
        this.json = json;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.TESTS_CONVERT;
    }

    @Override
    public Set<String> options() {
        return Set.of(OUT);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        String outOption = CliOptions.valueOrNull(arguments, OUT);
        Path target = outOption == null ? null : target(outOption);
        List<Path> files = TestFileSet.expand(operands);

        XmlCaseMerger merger = new XmlCaseMerger();
        for (Path file : files) {
            read(file, merger, messages);
        }
        List<ResultLine> results = merger.results();
        if (target != null) {
            write(target, results);
        }
        output.info(json.writeValueAsString(summary(files.size(), results, target)));
    }

    /** Reads one JUnit XML file into {@code merger}; a file that is refused stops the command with its problem and line. */
    static void read(Path file, XmlCaseMerger merger, CliMessages messages) {
        try (InputStream raw = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS);
                TestFileInput.Opened opened = TestFileInput.open(raw, Files.size(file))) {
            if (opened.syntax() != TestFileSyntax.JUNIT_XML) {
                throw new FailureException(ErrorCode.TESTS_FILE_INVALID, file.toString(),
                        messages.get("tests.problem.NOT_XML"), "1");
            }
            JUnitXmlReader.read(opened.content(), merger::add);
        } catch (IngestFormatException refused) {
            throw new FailureException(ErrorCode.TESTS_FILE_INVALID, refused, file.toString(),
                    messages.get(problemKey(refused.problem())), Long.toString(refused.line()));
        } catch (IOException unreadable) {
            throw new FailureException(ErrorCode.TESTS_FILE_INVALID, unreadable, file.toString(),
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
            case TOO_MANY_ATTRIBUTES -> "tests.problem.TOO_MANY_ATTRIBUTES";
            case NOT_JUNIT -> "tests.problem.NOT_JUNIT";
            case TOO_MANY_CASES -> "tests.problem.TOO_MANY_CASES";
            case BAD_ENCODING -> "tests.problem.BAD_ENCODING";
            case LINE_TOO_LONG -> "tests.problem.LINE_TOO_LONG";
            case BAD_JSON -> "tests.problem.BAD_JSON";
            case JSON_LIMIT -> "tests.problem.JSON_LIMIT";
            case DUPLICATE_FIELD -> "tests.problem.DUPLICATE_FIELD";
            case NO_FORMAT_VERSION -> "tests.problem.NO_FORMAT_VERSION";
            case UNKNOWN_FORMAT_VERSION -> "tests.problem.UNKNOWN_FORMAT_VERSION";
            case NO_HEADER -> "tests.problem.NO_HEADER";
            case HEADER_TWICE -> "tests.problem.HEADER_TWICE";
            case UNKNOWN_KIND -> "tests.problem.UNKNOWN_KIND";
            case PROJECT_FIELD -> "tests.problem.PROJECT_FIELD";
            case BAD_FIELD -> "tests.problem.BAD_FIELD";
            case BAD_KEY -> "tests.problem.BAD_KEY";
            case KEY_TWICE -> "tests.problem.KEY_TWICE";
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

    /** The output file {@code raw}: a new file in an existing, non-link folder rejecting unsafe Windows/UNC paths. */
    static Path target(String raw) {
        return TestsScanCommand.checkedOutTarget(raw);
    }

    /** Writes the lines to a temporary file next to the target and moves it into place, so a refusal leaves nothing behind. */
    static void write(Path target, List<? extends TestRecord> lines) {
        try {
            TestsScanCommand.assertOutTargetClear(target);
            try (TemporaryFile temp = new TemporaryFile(
                    Files.createTempFile(target.getParent(), ".veridger-tests-", ".part"))) {
                Path temporary = temp.path();
                try (BufferedWriter out = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                    TestNdjsonWriter writer = new TestNdjsonWriter(out);
                    writer.write(new TestRecord.Header(TOOL, ProductVersion.current().text(), 1));
                    for (TestRecord line : lines) {
                        writer.write(line);
                    }
                }
                TestsScanCommand.assertOutTargetClear(target);
                Files.move(temporary, target);
                temp.moved();
            }
        } catch (IOException failed) {
            throw new FailureException(ErrorCode.TESTS_OUT_FAILED, failed, target.toString(),
                    failed.getClass().getSimpleName());
        }
    }

    static Summary summary(int files, List<ResultLine> results, @Nullable Path target) {
        Map<TestOutcome, Integer> outcomes = new EnumMap<>(TestOutcome.class);
        int flaky = 0;
        for (ResultLine result : results) {
            outcomes.merge(result.outcome(), 1, Integer::sum);
            flaky += result.flaky() ? 1 : 0;
        }
        List<String> preview = results.stream().limit(PREVIEW_KEYS).map(TestsConvertCommand::previewKey).toList();
        return new Summary(files, results.size(), outcomes.getOrDefault(TestOutcome.PASS, 0),
                outcomes.getOrDefault(TestOutcome.FAIL, 0), outcomes.getOrDefault(TestOutcome.ERROR, 0),
                outcomes.getOrDefault(TestOutcome.SKIP, 0), flaky, preview, target == null ? null : target.toString());
    }

    private static String previewKey(ResultLine result) {
        var testRef = result.testRef();
        return testRef != null ? testRef.value() : Objects.requireNonNull(result.caseId());
    }

    /** What the command prints: the counts, the first keys and the file written, if any. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Summary(int files, int cases, int pass, int fail, int error, int skip, int flaky, List<String> firstTestRefs,
            @Nullable String out) {
    }
}
