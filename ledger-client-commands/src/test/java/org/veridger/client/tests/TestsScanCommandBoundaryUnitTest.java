// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestConstructor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.veridger.adapter.junit5.TestEntry;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.ClientErrorCode;
import org.veridger.client.attachment.CiUploadClient;
import org.veridger.commandline.CliException;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.CommandLines;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.ErrorKey;
import org.veridger.commandline.NewTarget;
import org.veridger.commandline.testing.Calls;
import org.veridger.commandline.testing.RecordingOutput;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The options, the files and the limits of tests-scan on plain values, without the wiring of the command line tool. */
@VeridgerKind("UNIT")
@SpringJUnitConfig(TestsScanCommandBoundaryUnitTest.Scan.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@ResourceLock("the logs of tests-scan")
class TestsScanCommandBoundaryUnitTest {

    private static final String ALPHA = "package demo; @VeridgerKind(\"UNIT\") class AlphaTest { @Test void a() {} }\n";
    private static final String BETA = "package demo; @VeridgerKind(\"UNIT\") class BetaTest { @Test void b() {} }\n";

    @TempDir
    Path tmp;

    /** The command as the product configures it, with the JSON mapper of Spring Boot. */
    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(JacksonAutoConfiguration.class)
    @Import(ScanConfiguration.class)
    static class Scan {
    }

    @MockitoBean
    private CiUploadClient ciClient;
    private final TestsScanCommand command;
    private final JsonMapper json;
    private final RecordingOutput output = new RecordingOutput();

    TestsScanCommandBoundaryUnitTest(TestsScanCommand command, JsonMapper json) {
        this.command = command;
        this.json = json;
    }

    private static CliMessages messages() {
        CliMessages messages = mock(CliMessages.class);
        when(messages.get(anyString())).thenAnswer(call -> call.getArgument(0));
        return messages;
    }

    /** The command as a container assembles it over a lister of folders of this test. */
    private TestsScanCommand commandListingWith(SourceFiles.DirectoryLister lister) {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(CiUploadClient.class, () -> ciClient);
            context.registerBean(JsonMapper.class, () -> json);
            context.registerBean(LanguageDiscovery.class, () -> new ScanConfiguration().languageDiscovery());
            context.registerBean(SourceFiles.DirectoryLister.class, () -> lister);
            context.registerBean(SourceFiles.class);
            context.registerBean(TestsScanCommand.class);
            context.refresh();
            return context.getBean(TestsScanCommand.class);
        }
    }

    private CommandCall call() {
        return Calls.writing(output, messages());
    }

    private TestsScanCommand command() {
        return command;
    }

    private Path write(String path, String text) throws IOException {
        Path file = tmp.resolve(path);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    private static void assertRefused(ErrorKey code, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(CliException.class, refused -> assertThat(refused.code()).isEqualTo(code));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7688")
    @Test
    @DisplayName("a token file and an output are refused where no plain file can be: a folder, an unsafe path, an existing name")
    void pathsOfTheTokenAndTheOutput() throws IOException {
        Path existing = write("exists.ndjson", "x");
        Path folder = Files.createDirectories(tmp.resolve("folder"));
        for (String refused : List.of(folder.toString(), "C:relative.tok")) {
            assertRefused(ErrorCode.INVALID_OPTION_VALUE, () -> TestsScanCommand.checkedOidcTokenFile(Calls.silent(), refused));
        }
        assertThat(TestsScanCommand.checkedOidcTokenFile(Calls.silent(), tmp.resolve("missing-dir/tok.jwt").toString()))
                .endsWithRaw(Path.of("missing-dir", "tok.jwt"));
        for (Path refused : List.of(existing, tmp.resolve("no-such-dir/out.ndjson"), existing.resolve("child"))) {
            assertRefused(ErrorCode.TESTS_OUT_INVALID, () -> NewTarget.checked(Calls.silent(), refused.toString()));
        }

        List<TestEntry> tests = List.of(new TestEntry("demo.A.t()", "UNIT", List.of(), "junit5", "A.java", false));
        assertRefused(ErrorCode.TESTS_OUT_INVALID, () -> TestsScanCommand.writeManifest(existing, "junit5", tests));
        assertRefused(ErrorCode.TESTS_OUT_FAILED,
                () -> TestsScanCommand.writeManifest(tmp.resolve("nonexistent/out.ndjson"), "junit5", tests));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7689")
    @Test
    @DisplayName("the tests of all files are counted together")
    void theTestsOfAllFilesAreCounted() throws IOException {
        write("repo/AlphaTest.java", ALPHA);
        write("repo/sub/BetaTest.java", BETA);
        String repo = tmp.resolve("repo").toString();
        DefaultApplicationArguments root = new DefaultApplicationArguments("--root=" + repo);

        CommandLines.run(command(), List.of(repo), root, call());
        assertThat(json.readTree(output.info()).path("tests").asInt()).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8816")
    @Test
    @DisplayName("files that are read side by side keep their order, and of the files that cannot be read the first is told")
    void filesReadSideBySideKeepTheirOrder() throws IOException {
        for (int n = 100; n < 180; n++) {
            write("repo/A" + n + "Test.java",
                    "package demo; @VeridgerKind(\"UNIT\") class A" + n + "Test { @Test void t() {} }\n");
        }
        String repo = tmp.resolve("repo").toString();
        DefaultApplicationArguments options = new DefaultApplicationArguments("--root=" + repo, "--unnumbered");

        CommandLines.run(command(), List.of(repo), options, call());

        assertThat(json.readTree(output.info()).path("unnumbered").valueStream().map(test -> test.path("path").asString()))
                .containsExactlyElementsOf(IntStream.range(100, 180).mapToObj(n -> "A" + n + "Test.java").toList());
        for (int n : new int[] {130, 131, 170}) {
            Files.write(tmp.resolve("repo/A" + n + "Test.java"), new byte[] {(byte) 0xC3, 0x28});
        }
        for (int round = 0; round < 20; round++) {
            assertThatThrownBy(() -> CommandLines.run(command(), List.of(repo), options, call()))
                    .isInstanceOfSatisfying(CliException.class,
                            refused -> assertThat(refused.arguments()).first().asString().endsWith("A130Test.java"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7690")
    @Test
    @DisplayName("--ci sends the manifest of the scan, with the token file whether it is there already or not, and leaves no file")
    void ciUpload() throws IOException {
        Path source = write("repo/AlphaTest.java", ALPHA);
        Path token = write("oidc.jwt", "header.payload.sig");
        when(ciClient.upload(any(), any())).thenReturn("{\"ok\":true}");

        for (Path tokenFile : List.of(token, tmp.resolve("future.jwt"))) {
            CommandLines.run(command(), List.of(source.toString()), new DefaultApplicationArguments("--root=" + tmp, "--ci", "--project=P",
                    "--oidc", "--oidc-token-file=" + tokenFile, "--url=https://example.test",
                    "--operation-key=scan-" + tokenFile.getFileName()), call());
        }

        ArgumentCaptor<CiUploadClient.Request> requests = ArgumentCaptor.forClass(CiUploadClient.Request.class);
        verify(ciClient, times(2)).upload(any(), requests.capture());
        assertThat(requests.getAllValues()).allSatisfy(request -> {
            assertThat(request.format()).isEqualTo("MANIFEST_NDJSON");
            assertThat(request.sync()).isTrue();
            assertThat(request.file()).doesNotExist();
        }).extracting(CiUploadClient.Request::operationKey).containsExactly("scan-oidc.jwt", "scan-future.jwt");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7691")
    @ParameterizedTest
    @ValueSource(strings = {"--exclude=   ", "--lang=,,,", "--lang=rust", "--unnumbered --out=x.ndjson", "--unnumbered=yes",
            "--unnumbered --ci --project=P --operation-key=k", "--ci --project=P --milestone=1.0 --milestone-id=id --operation-key=k",
            "--ci --project=P --oidc-token-file=t.jwt --operation-key=k", "--project=P"})
    @DisplayName("options that are wrong or do not go together are refused before a file is read")
    void optionsThatAreRefused(String options) {
        TestsScanCommand withoutFiles = commandListingWith(folder -> {
            throw new AssertionError("the folder is read: " + folder);
        });

        assertRefused(ErrorCode.INVALID_OPTION_VALUE, () -> CommandLines.run(withoutFiles, List.of(tmp.toString()),
                new DefaultApplicationArguments(options.split("(?<=\\S) (?=--)")), call()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7692")
    @Test
    @DisplayName("--lang and --exclude filter the files of folders and named files alike; nothing left is an error, and so is a file that is there under an unsafe name")
    void filters() throws IOException {
        Path java = write("repo/AlphaTest.java", ALPHA);
        write("repo/sub/BetaTest.java", BETA);
        String repo = tmp.resolve("repo").toString();

        CommandLines.run(command(), List.of(repo), new DefaultApplicationArguments("--root=" + repo, "--exclude=sub"), call());
        assertThat(json.readTree(output.info()).path("firstTests")).extracting(JsonNode::asString)
                .containsExactly("demo.AlphaTest.a()");
        assertRefused(ClientErrorCode.TESTS_NO_FILES, () -> CommandLines.run(command(), List.of(java.toString()),
                new DefaultApplicationArguments("--root=" + repo, "--lang=js,python"), call()));
        Path otherRoot = Files.createDirectories(tmp.resolve("other-root"));
        assertRefused(ClientErrorCode.TESTS_NO_FILES, () -> CommandLines.run(command(), List.of(java.toString()),
                new DefaultApplicationArguments("--root=" + otherRoot, "--exclude=AlphaTest.java"), call()));
        Path unsafe = write("repo/Beta\u200FTest.java", BETA);
        assertRefused(ClientErrorCode.TESTS_NO_FILES, () -> CommandLines.run(command(), List.of(unsafe.toString()),
                new DefaultApplicationArguments("--root=" + repo), call()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7693")
    @Test
    @DisplayName("--lang takes the usual names of each language in any letter case")
    void languages() {
        assertThat(List.of("java", " JAVA ")).allMatch(name -> SourceScanLanguage.parse(name) == SourceScanLanguage.JAVA);
        assertThat(List.of("js", "ts", "javascript", "TypeScript", "node"))
                .allMatch(name -> SourceScanLanguage.parse(name) == SourceScanLanguage.JS);
        assertThat(List.of("py", "python")).allMatch(name -> SourceScanLanguage.parse(name) == SourceScanLanguage.PYTHON);
        assertThat(List.of("rust", "", "  ")).allMatch(name -> SourceScanLanguage.parse(name) == null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7694")
    @Test
    @DisplayName("a walk holds one open folder at a time however deep the tree is: a folder's listing is closed before its subfolders are entered")
    void theWalkHoldsOneFolderOpenAtATime() throws IOException {
        StringBuilder folder = new StringBuilder("deep");
        for (int depth = 0; depth < 6; depth++) {
            folder.append("/level").append(depth);
            write(folder + "/Level" + depth + "Test.java",
                    "@VeridgerKind(\"UNIT\") class Level" + depth + "Test { @org.junit.jupiter.api.Test void t() {} }\n");
        }
        AtomicInteger open = new AtomicInteger();
        AtomicInteger mostOpen = new AtomicInteger();
        SourceFiles.DirectoryLister counting = dir -> {
            mostOpen.accumulateAndGet(open.incrementAndGet(), Math::max);
            try (Stream<Path> listing = Files.list(dir)) {
                return listing.toList().stream().onClose(open::decrementAndGet);
            }
        };
        TestsScanCommand command = commandListingWith(counting);

        CommandLines.run(command, List.of(tmp.resolve("deep").toString()), new DefaultApplicationArguments("--root=" + tmp), call());

        assertThat(output.info()).contains("\"tests\":6");
        assertThat(mostOpen).hasValue(1);
        assertThat(open).hasValue(0);
    }

    /** What the logger of {@code type} writes while {@code work} runs; a class that runs beside this one may add to it. */
    private static List<ILoggingEvent> logOf(Class<?> type, Runnable work) {
        Logger logger = (Logger) LoggerFactory.getLogger(type);
        ListAppender<ILoggingEvent> events = new ListAppender<>();
        events.list = new CopyOnWriteArrayList<>();
        events.start();
        logger.addAppender(events);
        try {
            work.run();
        } finally {
            logger.detachAppender(events);
        }
        return events.list;
    }

    private static void assertWarned(List<ILoggingEvent> events, Path path, Class<? extends Exception> cause) {
        assertThat(events).filteredOn(event -> event.getFormattedMessage().contains(path.toString())).singleElement()
                .satisfies(event -> {
                    assertThat(event.getLevel()).isEqualTo(Level.WARN);
                    assertThat(event.getThrowableProxy()).isNotNull();
                    assertThat(event.getThrowableProxy().getClassName()).isEqualTo(cause.getName());
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7695")
    @Test
    @DisplayName("a temporary scan file that cannot be deleted is logged as a warning with the failure, not dropped")
    void aFileThatCannotBeDeletedIsLoggedWithItsFailure() throws IOException {
        Path held = write("not-empty/inside.txt", "x").getParent();

        assertWarned(logOf(TestsScanCommand.class, () -> TestsScanCommand.deleteQuietly(held)), held,
                DirectoryNotEmptyException.class);
        assertThat(held).isDirectory();
        assertThat(logOf(TestsScanCommand.class, () -> TestsScanCommand.deleteQuietly(null))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7696")
    @Test
    @DisplayName("a discoverer work folder that cannot be listed to delete it is logged as a warning with the failure, not swallowed")
    void aDiscovererWorkFolderThatCannotBeListedIsLoggedWithItsFailure() {
        Path missing = tmp.resolve("definitely-does-not-exist");

        assertWarned(logOf(LanguageDiscovery.class, () -> LanguageDiscovery.deleteQuietly(missing)), missing,
                NoSuchFileException.class);
    }
}
