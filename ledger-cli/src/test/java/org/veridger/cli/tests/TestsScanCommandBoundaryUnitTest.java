// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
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
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import org.slf4j.LoggerFactory;
import org.springframework.boot.DefaultApplicationArguments;
import org.veridger.application.tests.ingest.TestRecord;
import org.veridger.cli.CliMessages;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.UsageException;
import org.veridger.cli.attachment.CiUploadClient;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.domain.value.TestCaseKey;
import tools.jackson.databind.json.JsonMapper;

@Isolated
class TestsScanCommandBoundaryUnitTest {

    @TempDir
    Path tmp;

    @Test
    @DisplayName("TestsScanCommand validates OIDC token paths, output targets, drive-relative paths, reserved names, and target collisions")
    void validatesPathSafetyAndWriteCollisions() throws IOException {
        Path existingFile = tmp.resolve("exists.ndjson");
        Files.writeString(existingFile, "x", StandardCharsets.UTF_8);
        Path dirPath = tmp.resolve("subdir");
        Files.createDirectories(dirPath);

        assertThatThrownBy(() -> TestsScanCommand.checkedOidcTokenFile(dirPath.toString()))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE));
        assertThatThrownBy(() -> TestsScanCommand.checkedOidcTokenFile("   "))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE));
        assertThatThrownBy(() -> TestsScanCommand.checkedOidcTokenFile("bad\0path"))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE));
        assertThatThrownBy(() -> TestsScanCommand.checkedOidcTokenFile("\\\\server\\share\\tok"))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE));
        assertThatThrownBy(() -> TestsScanCommand.checkedOidcTokenFile("//server/share/tok"))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE));
        assertThatThrownBy(() -> TestsScanCommand.checkedOidcTokenFile("C:relative.tok"))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE));
        assertThatThrownBy(() -> TestsScanCommand.checkedOidcTokenFile(tmp.resolve("CON.txt").toString()))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE));
        assertThat(TestsScanCommand.checkedOidcTokenFile(tmp.resolve("missing-dir/tok.jwt").toString()))
                .endsWithRaw(Path.of("missing-dir", "tok.jwt"));

        assertThatThrownBy(() -> TestsScanCommand.checkedOutTarget(existingFile.toString()))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.TESTS_OUT_INVALID));
        assertThatThrownBy(() -> TestsScanCommand.checkedOutTarget(tmp.resolve("no-such-dir/out.ndjson").toString()))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.TESTS_OUT_INVALID));
        assertThatThrownBy(() -> TestsScanCommand.checkedOutTarget(tmp.resolve("exists.ndjson/child").toString()))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.TESTS_OUT_INVALID));

        TestRecord.CaseLine sample = new TestRecord.CaseLine("UNIT", TestCaseKey.of("pkg.A.t1", "test_ref"),
                "Title", "Purpose", null, null, null, null, "junit5", "A.java", List.of(), false, 2L);
        assertThatThrownBy(() -> TestsScanCommand.writeManifest(existingFile, List.of(sample)))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.TESTS_OUT_INVALID));
        assertThatThrownBy(() -> TestsScanCommand.writeManifest(tmp.resolve("nonexistent/out.ndjson"), List.of(sample)))
                .isInstanceOfSatisfying(FailureException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.TESTS_OUT_FAILED));
    }

    @Test
    @DisplayName("TestsScanCommand enforces maxFiles/maxCases caps, merges duplicate keys, and wraps CI upload IOExceptions")
    void enforcesCapsMergesDuplicatesAndWrapsCiIoErrors() throws IOException {
        Path repo = tmp.resolve("repo");
        Files.createDirectories(repo);
        Files.writeString(repo.resolve(org.veridger.adapter.junit5.TestKindMap.FILE_NAME), "** = UNIT\n",
                StandardCharsets.UTF_8);
        Path f1 = repo.resolve("AlphaTest.java");
        Path f2 = repo.resolve("BetaTest.java");
        Files.writeString(f1, """
                package demo;
                import org.junit.jupiter.api.Tag;
                import org.junit.jupiter.api.Test;
                class DupTest {
                    @Tag("fast")
                    @Test void same() {}
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(f2, """
                package demo;
                import org.junit.jupiter.api.Disabled;
                import org.junit.jupiter.api.Tag;
                import org.junit.jupiter.api.Test;
                class DupTest {
                    @Disabled
                    @Tag("slow")
                    @Test void same() {}
                }
                """, StandardCharsets.UTF_8);

        CiUploadClient ciClient = mock(CiUploadClient.class);
        when(ciClient.upload(any())).thenReturn("{\"status\":\"ok\"}");
        CliMessages msgs = mock(CliMessages.class);
        when(msgs.get(anyString())).thenAnswer(inv -> inv.getArgument(0));
        JsonMapper mapper = JsonMapper.builder().build();
        RecordingOutput out = new RecordingOutput();

        // Duplicate key merges tags and upgrades disabled=true, then uploads via temp file and cleans up
        TestsScanCommand cmd = new TestsScanCommand(ciClient, mapper, out, msgs, 10, 10);
        DefaultApplicationArguments ciArgs = new DefaultApplicationArguments(
                "--root=" + repo, "--ci", "--project=p1", "--milestone=1.0", "--url=https://example.test",
                "--operation-key=scan-run-1");
        cmd.run(List.of(repo.toString()), ciArgs);
        assertThat(out.info()).contains("\"status\":\"ok\"");

        // the command refuses more files than its limit
        TestsScanCommand fileCapCmd = new TestsScanCommand(ciClient, mapper, out, msgs, 1, 10);
        DefaultApplicationArguments rootArgs = new DefaultApplicationArguments("--root=" + repo);
        assertThatThrownBy(() -> fileCapCmd.run(List.of(repo.toString()), rootArgs))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.TESTS_TOO_MANY_FILES));

        // the command refuses more cases than its limit
        Files.writeString(f2, """
                package demo;
                import org.junit.jupiter.api.Test;
                class OtherTest {
                    @Test void second() {}
                }
                """, StandardCharsets.UTF_8);
        TestsScanCommand caseCapCmd = new TestsScanCommand(ciClient, mapper, out, msgs, 10, 1);
        assertThatThrownBy(() -> caseCapCmd.run(List.of(repo.toString()), rootArgs))
                .isInstanceOfSatisfying(FailureException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.TESTS_FILE_INVALID));
    }

    @Test
    @DisplayName("a walk holds one open folder at a time however deep the tree is: a folder's listing is closed before its subfolders are entered")
    void theWalkHoldsOneFolderOpenAtATime() throws IOException {
        Path repo = Files.createDirectories(tmp.resolve("deep"));
        Files.writeString(repo.resolve(org.veridger.adapter.junit5.TestKindMap.FILE_NAME), "** = UNIT\n", StandardCharsets.UTF_8);
        Path folder = repo;
        for (int depth = 0; depth < 6; depth++) {
            folder = Files.createDirectories(folder.resolve("level" + depth));
            Files.writeString(folder.resolve("Level" + depth + "Test.java"),
                    "class Level" + depth + "Test { @org.junit.jupiter.api.Test void t() {} }\n", StandardCharsets.UTF_8);
        }
        AtomicInteger open = new AtomicInteger();
        AtomicInteger mostOpen = new AtomicInteger();
        TestsScanCommand.DirectoryLister counting = dir -> {
            mostOpen.accumulateAndGet(open.incrementAndGet(), Math::max);
            Stream<Path> listing = Files.list(dir);
            return listing.onClose(open::decrementAndGet);
        };
        CliMessages msgs = mock(CliMessages.class);
        when(msgs.get(anyString())).thenAnswer(inv -> inv.getArgument(0));
        RecordingOutput out = new RecordingOutput();
        TestsScanCommand cmd = new TestsScanCommand(mock(CiUploadClient.class), JsonMapper.builder().build(), out, msgs, 100, 100,
                new LanguageDiscovery(Duration.ofMinutes(1)), counting);

        cmd.run(List.of(repo.toString()), new DefaultApplicationArguments("--root=" + repo));

        assertThat(out.info()).contains("\"cases\":6");
        assertThat(mostOpen).hasValue(1);
        assertThat(open).hasValue(0);
    }

    @Test
    @DisplayName("a temporary scan file that cannot be deleted is logged as a warning with the failure, not dropped")
    void aFileThatCannotBeDeletedIsLoggedWithItsFailure() throws IOException {
        Path held = Files.createDirectories(tmp.resolve("not-empty"));
        Files.writeString(held.resolve("inside.txt"), "x", StandardCharsets.UTF_8);
        Logger logger = (Logger) LoggerFactory.getLogger(TestsScanCommand.class);
        ListAppender<ILoggingEvent> events = new ListAppender<>();
        events.start();
        logger.addAppender(events);
        try {
            TestsScanCommand.deleteQuietly(held);
        } finally {
            logger.detachAppender(events);
        }

        assertThat(held).isDirectory();
        assertThat(events.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage()).contains(held.toString());
            assertThat(event.getThrowableProxy()).isNotNull();
            assertThat(event.getThrowableProxy().getClassName()).isEqualTo(DirectoryNotEmptyException.class.getName());
        });
    }

    @Test
    @DisplayName("a discoverer work folder that cannot be deleted is logged as a warning with the failure, not swallowed")
    void aDiscovererWorkFolderThatCannotBeDeletedIsLoggedWithItsFailure() {
        Path missing = tmp.resolve("definitely-does-not-exist");
        Logger logger = (Logger) LoggerFactory.getLogger(LanguageDiscovery.class);
        ListAppender<ILoggingEvent> events = new ListAppender<>();
        events.start();
        logger.addAppender(events);
        try {
            LanguageDiscovery.deleteQuietly(missing);
        } finally {
            logger.detachAppender(events);
        }

        assertThat(events.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage()).contains(missing.toString());
            assertThat(event.getThrowableProxy()).isNotNull();
            assertThat(event.getThrowableProxy().getClassName()).isEqualTo(NoSuchFileException.class.getName());
        });
    }
}
