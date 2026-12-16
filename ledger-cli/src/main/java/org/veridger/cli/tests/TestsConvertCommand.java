// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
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
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.value.TestCaseText;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code tests-convert <file-or-glob>... [--out=<file>] [--manifest] [--framework=<name>]}: reads JUnit XML files (Maven
 * Surefire, Gradle, jest-junit, the junit reporter of Vitest, pytest {@code --junitxml}), plain or gzip, and writes them as one
 * file of the Veridger test manifest v1: a header and one result line for each case key (or, with {@code --manifest}, one case
 * line, for {@code tests-sync}). A retry that the reporter records becomes PASS with {@code flaky} and the attempts. It works on
 * this machine only: no server, no database and no project, since a file never names the project. Without {@code --out} it
 * writes nothing and only prints the counts and the first keys, to preview how the keys come out. A file that breaks a limit is
 * refused with its line, and nothing is written.
 */
@Component
public class TestsConvertCommand implements Command {

    static final String OUT = "out";
    static final String MANIFEST = "manifest";
    static final String FRAMEWORK = "framework";
    static final String DEFAULT_KIND = "default-kind";

    static final String TOOL = "ledger-cli tests-convert";
    private static final int PREVIEW_KEYS = 5;
    private static final Pattern FRAMEWORK_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,31}");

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
        return Set.of(OUT, MANIFEST, FRAMEWORK, DEFAULT_KIND);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        boolean manifest = CliOptions.flag(arguments, MANIFEST);
        String framework = CliOptions.valueOrNull(arguments, FRAMEWORK);
        if (framework != null && !FRAMEWORK_NAME.matcher(framework).matches()) {
            throw new UsageException(ErrorCode.TESTS_FRAMEWORK_INVALID, framework);
        }
        String defaultKindRaw = CliOptions.valueOrNull(arguments, DEFAULT_KIND);
        String defaultKind = "UNIT";
        if (defaultKindRaw != null) {
            try {
                defaultKind = TestCaseText.requiredKindCode(defaultKindRaw, DEFAULT_KIND);
            } catch (ValidationException invalid) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE, invalid);
            }
        }
        String outOption = CliOptions.valueOrNull(arguments, OUT);
        Path target = outOption == null ? null : target(outOption);
        List<Path> files = TestFileSet.expand(operands);

        XmlCaseMerger merger = new XmlCaseMerger();
        for (Path file : files) {
            read(file, merger, messages);
        }
        List<ResultLine> results = merger.results();
        List<? extends TestRecord> lines = manifest ? merger.cases(framework, defaultKind) : results;
        if (target != null) {
            write(target, lines);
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
                    messages.get("tests.problem." + refused.problem().name()), Long.toString(refused.line()));
        } catch (IOException unreadable) {
            throw new FailureException(ErrorCode.TESTS_FILE_INVALID, unreadable, file.toString(),
                    messages.get("tests.problem." + IngestProblem.UNREADABLE.name()), "0");
        }
    }

    /** The output file {@code raw}: a new file in an existing folder. */
    static Path target(String raw) {
        Path target;
        try {
            target = Path.of(raw).toAbsolutePath().normalize();
        } catch (InvalidPathException invalid) {
            throw new UsageException(ErrorCode.TESTS_OUT_INVALID, invalid, raw);
        }
        if (target.getParent() == null || !Files.isDirectory(target.getParent())
                || Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new UsageException(ErrorCode.TESTS_OUT_INVALID, target.toString());
        }
        return target;
    }

    /** Writes the lines to a temporary file next to the target and moves it into place, so a refusal leaves nothing behind. */
    static void write(Path target, List<? extends TestRecord> lines) {
        try {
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
                Files.move(temporary, target);
                temp.moved();
            }
        } catch (IOException failed) {
            throw new FailureException(ErrorCode.TESTS_OUT_FAILED, failed, target.toString(),
                    failed.getClass().getSimpleName());
        }
    }

    private static Summary summary(int files, List<ResultLine> results, Path target) {
        Map<TestOutcome, Integer> outcomes = new EnumMap<>(TestOutcome.class);
        int flaky = 0;
        for (ResultLine result : results) {
            outcomes.merge(result.outcome(), 1, Integer::sum);
            flaky += result.flaky() ? 1 : 0;
        }
        List<String> preview = results.stream().limit(PREVIEW_KEYS)
                .map(r -> r.testRef() != null ? r.testRef().value() : r.caseId()).toList();
        return new Summary(files, results.size(), outcomes.getOrDefault(TestOutcome.PASS, 0),
                outcomes.getOrDefault(TestOutcome.FAIL, 0), outcomes.getOrDefault(TestOutcome.ERROR, 0),
                outcomes.getOrDefault(TestOutcome.SKIP, 0), flaky, preview, target == null ? null : target.toString());
    }

    /** What the command prints: the counts, the first keys and the file written, if any. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Summary(int files, int cases, int pass, int fail, int error, int skip, int flaky, List<String> firstKeys,
            String out) {
    }
}
