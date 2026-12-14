// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.ManifestFormat.CaseEntry;
import org.veridger.adapter.junit5.ManifestFormat.Outcome;
import org.veridger.adapter.junit5.ManifestFormat.ResultEntry;
import org.veridger.adapter.junit5.ManifestFormat.ResultFold;
import org.veridger.testing.DirectoryLinks;

class ManifestFormatTest {

    @TempDir
    Path tmp;

    @Test
    @DisplayName("Key normalization strips whitespace, applies NFC, enforces 512 UTF-8 bytes, and rejects control chars and ledger IDs")
    void keyNormalizationAndValidation() {
        String nfd = "  cafe\u0301.test()  ";
        assertThat(ManifestFormat.normalizeKey(nfd)).isEqualTo("caf\u00e9.test()");

        String exact512 = "a".repeat(512);
        assertThat(ManifestFormat.normalizeKey(exact512)).hasSize(512);
        assertThatThrownBy(() -> ManifestFormat.normalizeKey("a".repeat(513)))
                .isInstanceOf(IllegalArgumentException.class);
        String multibyteOver = "\u00e9".repeat(257); // 514 UTF-8 bytes
        assertThatThrownBy(() -> ManifestFormat.normalizeKey(multibyteOver))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> ManifestFormat.normalizeKey(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestFormat.normalizeKey("   ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestFormat.normalizeKey("a\nb")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestFormat.normalizeKey("a\u202eb")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestFormat.normalizeKey("org.example.ACME-T-0001.test()"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(ManifestFormat.containsLedgerId("see ACME-I-0001")).isTrue();
        assertThat(ManifestFormat.containsLedgerId("plain text")).isFalse();
        assertThat(ManifestFormat.containsLedgerId(null)).isFalse();
    }

    @Test
    @DisplayName("Free text masking, ANSI stripping, first-line extraction, path normalization, and code-point clipping match server limits")
    void sanitizationAndClipping() {
        assertThat(ManifestFormat.maskLedgerIds("fix ACME-I-0001 and STUDIO-ADR-0012")).isEqualTo("fix [id] and [id]");
        assertThat(ManifestFormat.maskLedgerIds(null)).isNull();

        String ansiMultiline = "\n  \n\u001B[31mAssertionError: expected 1 for ACME-T-0007\u001B[0m\n\tat CartTest.java:42\n";
        assertThat(ManifestFormat.sanitizeMessage(ansiMultiline)).isEqualTo("AssertionError: expected 1 for [id]");
        assertThat(ManifestFormat.sanitizeMessage("   \n\t\n")).isNull();
        assertThat(ManifestFormat.sanitizeMessage(null)).isNull();
        assertThat(ManifestFormat.sanitizeMessage("\u0000\u200B")).isNull();

        String longSurrogates = "\uD83D\uDE00".repeat(2005);
        String clipped = ManifestFormat.sanitizeMessage(longSurrogates);
        assertThat(clipped.codePointCount(0, clipped.length())).isEqualTo(2000);

        assertThat(ManifestFormat.sanitizePath(".\\src\\test\\java\\ACME-I-0003\\CartTest.java"))
                .isEqualTo("src/test/java/[id]/CartTest.java");
        assertThat(ManifestFormat.sanitizePath("./a/b.java")).isEqualTo("a/b.java");
        assertThat(ManifestFormat.sanitizePath("x".repeat(1001))).isNull();
        assertThat(ManifestFormat.sanitizePath("   ")).isNull();
        assertThat(ManifestFormat.sanitizePath(null)).isNull();

        assertThat(ManifestFormat.sanitizeFramework("  junit5  ")).isEqualTo("junit5");
        assertThat(ManifestFormat.sanitizeFramework("   ")).isNull();
        assertThat(ManifestFormat.sanitizeFramework(null)).isNull();
        assertThatThrownBy(() -> ManifestFormat.sanitizeFramework("../bad"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Tag normalization deduplicates, sorts, and enforces comma, ledger-ID, count, and joined length limits")
    void tagNormalization() {
        assertThat(ManifestFormat.normalizeTags(List.of("slow", "api", "slow", "  ", "cafe\u0301")))
                .containsExactly("api", "caf\u00e9", "slow");
        assertThat(ManifestFormat.normalizeTags(null)).isEmpty();
        assertThat(ManifestFormat.normalizeTags(List.of())).isEmpty();

        assertThatThrownBy(() -> ManifestFormat.normalizeTags(List.of("a,b")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestFormat.normalizeTags(List.of("ACME-T-0001")))
                .isInstanceOf(IllegalArgumentException.class);

        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i < 101; i++) {
            tooMany.add("t" + i);
        }
        assertThatThrownBy(() -> ManifestFormat.normalizeTags(tooMany))
                .isInstanceOf(IllegalArgumentException.class);

        List<String> tooLongJoined = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tooLongJoined.add("tag" + i + "_" + "x".repeat(100));
        }
        assertThatThrownBy(() -> ManifestFormat.normalizeTags(tooLongJoined))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("ResultFold matches XmlCaseMerger retry and precedence rules and validates ResultEntry invariants")
    void resultFoldingAndInvariants() {
        ResultFold flakyFold = new ResultFold("org.example.CartTest.retries()");
        flakyFold.addAttempt(Outcome.FAIL, 50L, "first failure ACME-I-0009\nstack line");
        flakyFold.addAttempt(Outcome.PASS, 75L, null);
        ResultEntry flaky = flakyFold.toResult();
        assertThat(flaky.outcome()).isEqualTo(Outcome.PASS);
        assertThat(flaky.flaky()).isTrue();
        assertThat(flaky.attempts()).isEqualTo(2);
        assertThat(flaky.durationMs()).isEqualTo(125L);
        assertThat(flaky.message()).isEqualTo("first failure [id]");

        ResultFold worstFold = new ResultFold("org.example.CartTest.broken()");
        worstFold.addAttempt(Outcome.SKIP, 5L, "skipped");
        worstFold.addAttempt(Outcome.FAIL, 10L, "assertion failed");
        worstFold.addAttempt(Outcome.ERROR, 20L, "boom");
        ResultEntry worst = worstFold.toResult();
        assertThat(worst.outcome()).isEqualTo(Outcome.ERROR);
        assertThat(worst.flaky()).isFalse();
        assertThat(worst.attempts()).isEqualTo(3);
        assertThat(worst.durationMs()).isEqualTo(35L);
        assertThat(worst.message()).isEqualTo("boom");

        ResultFold capped = new ResultFold("org.example.CartTest.many()");
        for (int i = 0; i < 120; i++) {
            capped.addAttempt(Outcome.FAIL, Long.MAX_VALUE / 2, "fail");
        }
        ResultEntry cappedResult = capped.toResult();
        assertThat(cappedResult.attempts()).isEqualTo(100);
        assertThat(cappedResult.durationMs()).isEqualTo(Long.MAX_VALUE);

        ResultFold emptyFold = new ResultFold("org.example.CartTest.none()");
        assertThat(emptyFold.toResult().outcome()).isEqualTo(Outcome.SKIP);

        ResultFold preFlaky = new ResultFold("org.example.CartTest.preflaky()");
        preFlaky.addAggregated(Outcome.PASS, true, 2, 15L, "earlier timeout");
        preFlaky.addAggregated(Outcome.PASS, false, 1, null, null);
        assertThat(preFlaky.toResult()).satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(Outcome.PASS);
            assertThat(r.flaky()).isTrue();
            assertThat(r.attempts()).isEqualTo(3);
            assertThat(r.durationMs()).isEqualTo(15L);
            assertThat(r.message()).isEqualTo("earlier timeout");
        });

        ResultFold sameSeverity = new ResultFold("org.example.CartTest.twoFails()");
        sameSeverity.addAttempt(Outcome.FAIL, 10L, null);
        sameSeverity.addAttempt(Outcome.FAIL, 20L, "second has message");
        assertThat(sameSeverity.toResult().message()).isEqualTo("second has message");
        assertThatThrownBy(() -> sameSeverity.addAttempt(null, 1L, null))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(ManifestFormat.sanitizeFreeText(null, 10)).isNull();
        assertThat(ManifestFormat.sanitizeFreeText("   ", 10)).isNull();
        assertThat(ManifestFormat.sanitizeFreeText("\u0000\u200B", 10)).isNull();

        assertThatThrownBy(() -> new ResultEntry("k", null, false, 1, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ResultEntry("k", Outcome.FAIL, true, 2, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ResultEntry("k", Outcome.PASS, true, 1, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ResultEntry("k", Outcome.PASS, false, 101, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ResultEntry("k", Outcome.PASS, false, 1, -1L, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("JSON formatting preserves canonical field order and escapes quotes, backslashes, and control characters")
    void jsonFormattingAndEscaping() {
        String header = ManifestFormat.formatHeader("tool \"a\"\\b", "16.0.0");
        assertThat(header).isEqualTo(
                "{\"format_version\":1,\"kind\":\"header\",\"tool\":\"tool \\\"a\\\"\\\\b\",\"tool_version\":\"16.0.0\"}");

        CaseEntry c = new CaseEntry("org.example.T.m()", "junit5", "m()", "src/test/java/T.java",
                List.of("b", "a"), true);
        assertThat(ManifestFormat.formatCase(c)).isEqualTo(
                "{\"format_version\":1,\"kind\":\"case\",\"key\":\"org.example.T.m()\",\"framework\":\"junit5\","
                        + "\"name\":\"m()\",\"path\":\"src/test/java/T.java\",\"tags\":[\"a\",\"b\"],\"disabled\":true}");

        ResultEntry r = new ResultEntry("org.example.T.m()", Outcome.PASS, true, 2, 12L, "err \"x\"");
        assertThat(ManifestFormat.formatResult(r)).isEqualTo(
                "{\"format_version\":1,\"kind\":\"result\",\"key\":\"org.example.T.m()\",\"outcome\":\"PASS\","
                        + "\"flaky\":true,\"attempts\":2,\"duration_ms\":12,\"message\":\"err \\\"x\\\"\"}");

        StringBuilder escaped = new StringBuilder();
        ManifestFormat.appendJsonString(escaped, "a\b\f\n\r\t\u0001z");
        assertThat(escaped.toString()).isEqualTo("\"a\\b\\f\\n\\r\\t\\u0001z\"");
    }

    @Test
    @DisplayName("SafeFileWriter writes atomically and rejects UNC, mixed-slash UNC, device, reserved names, directories, and junctions/symlinks")
    void safeFileWriterGuards() throws Exception {
        Path out = tmp.resolve("nested/sub/results.ndjson");
        SafeFileWriter.writeLinesAtomically(out.toString(), List.of("{\"format_version\":1,\"kind\":\"header\"}"));
        assertThat(Files.readString(out, StandardCharsets.UTF_8))
                .isEqualTo("{\"format_version\":1,\"kind\":\"header\"}\n");

        SafeFileWriter.writeLinesAtomically(out.toString(), List.of("{\"format_version\":1,\"kind\":\"header\",\"tool\":\"v2\"}"));
        assertThat(Files.readString(out, StandardCharsets.UTF_8)).contains("\"tool\":\"v2\"");

        assertThatThrownBy(() -> SafeFileWriter.validateOutputPath("")).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> SafeFileWriter.validateOutputPath("a\0b.ndjson")).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> SafeFileWriter.validateOutputPath("\\\\host\\share\\out.ndjson"))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> SafeFileWriter.validateOutputPath("\\/host/share/out.ndjson"))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> SafeFileWriter.validateOutputPath("/\\host/share/out.ndjson"))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> SafeFileWriter.validateOutputPath("//host/share/out.ndjson"))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> SafeFileWriter.validateOutputPath("\\\\?\\C:\\out.ndjson"))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> SafeFileWriter.validateOutputPath("C:relative.ndjson"))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> SafeFileWriter.validateOutputPath("C:"))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> SafeFileWriter.validateOutputPath(tmp.resolve("NUL").toString()))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> SafeFileWriter.validateOutputPath(tmp.resolve("com1.txt").toString()))
                .isInstanceOf(IOException.class);
        assertThat(SafeFileWriter.isReservedWindowsName("CON. ")).isTrue();
        assertThat(SafeFileWriter.isUncOrDevicePath("a")).isFalse();
        assertThat(SafeFileWriter.isDriveRelativePath("a")).isFalse();
        assertThat(SafeFileWriter.isDriveRelativePath("c:rel.ndjson")).isTrue();
        assertThat(SafeFileWriter.isDriveRelativePath("1:notdrive")).isFalse();
        assertThat(SafeFileWriter.isDriveRelativePath("C:/abs.ndjson")).isFalse();
        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(tmp.toString(), List.of("x")))
                .isInstanceOf(IOException.class);

        Path regularFileAsParent = Files.writeString(tmp.resolve("not-a-dir"), "x");
        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(
                regularFileAsParent.resolve("child.ndjson").toString(), List.of("{\"format_version\":1,\"kind\":\"header\"}")))
                .isInstanceOf(IOException.class);

        Path realTargetDir = Files.createDirectories(tmp.resolve("real-target"));
        Path linkDir = tmp.resolve("linked-dir");
        DirectoryLinks.createDirectoryLink(linkDir, realTargetDir);
        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(
                linkDir.resolve("escaped.ndjson").toString(), List.of("{\"format_version\":1,\"kind\":\"header\"}")))
                .isInstanceOf(IOException.class);
        assertThat(realTargetDir.resolve("escaped.ndjson")).doesNotExist();
    }

    @Test
    @DisplayName("SafeFileWriter preserves the primary write/move failure and attaches temp cleanup IOException as suppressed")
    void safeFileWriterPreservesPrimaryExceptionWhenCleanupFails() {
        Path out = tmp.resolve("cleanup-failure/results.ndjson");
        IOException primary = new IOException("primary atomic move failed");
        IOException cleanup = new IOException("cleanup temp delete failed");
        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(
                out.toString(),
                List.of("{\"format_version\":1,\"kind\":\"header\"}"),
                (temp, target) -> {
                    throw primary;
                },
                temp -> {
                    Files.deleteIfExists(temp);
                    throw cleanup;
                }))
                .isSameAs(primary)
                .satisfies(thrown -> assertThat(thrown.getSuppressed()).containsExactly(cleanup));
        assertThat(out).doesNotExist();
    }
}
