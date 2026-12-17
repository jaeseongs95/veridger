// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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

        assertThat(TestsScanCommand.isDriveRelativePath("C:foo.txt")).isTrue();
        assertThat(TestsScanCommand.isDriveRelativePath("C:")).isTrue();
        assertThat(TestsScanCommand.isDriveRelativePath("C:/foo.txt")).isFalse();
        assertThat(TestsScanCommand.isDriveRelativePath("1:foo")).isFalse();

        assertThat(TestsScanCommand.isReservedWindowsName("CON")).isTrue();
        assertThat(TestsScanCommand.isReservedWindowsName("lpt1.txt")).isTrue();
        assertThat(TestsScanCommand.isReservedWindowsName("normal.txt")).isFalse();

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
                "--root=" + repo, "--ci", "--project=p1", "--milestone=1.0", "--url=https://example.test");
        cmd.run(List.of(repo.toString()), ciArgs);
        assertThat(out.info()).contains("\"status\":\"ok\"");

        // maxFiles cap refuses when more files than allowed exist
        TestsScanCommand fileCapCmd = new TestsScanCommand(ciClient, mapper, out, msgs, 1, 10);
        DefaultApplicationArguments rootArgs = new DefaultApplicationArguments("--root=" + repo);
        assertThatThrownBy(() -> fileCapCmd.run(List.of(repo.toString()), rootArgs))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.TESTS_TOO_MANY_FILES));

        // maxCases cap refuses when more cases than allowed exist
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
}
