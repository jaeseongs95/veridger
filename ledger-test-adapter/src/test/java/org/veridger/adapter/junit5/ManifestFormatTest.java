// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.veridger.adapter.junit5.ManifestFormat.CaseEntry;
import org.veridger.adapter.junit5.ManifestFormat.Outcome;
import org.veridger.adapter.junit5.ManifestFormat.ResultEntry;
import org.veridger.adapter.junit5.ManifestFormat.ResultFold;
import org.veridger.testing.DirectoryLinks;

class ManifestFormatTest {

    @TempDir
    Path tmp;

    @Test
    @DisplayName("test_ref normalization strips whitespace, applies NFC, enforces 512 UTF-8 bytes, and rejects control chars and both forms of ledger IDs")
    void keyNormalizationAndValidation() {
        String nfd = "  cafe\u0301.test()  ";
        assertThat(ManifestFormat.normalizeTestRef(nfd)).isEqualTo("café.test()");
        assertThat(ManifestFormat.normalizeKey(nfd)).isEqualTo("café.test()");

        String exact512 = "a".repeat(512);
        assertThat(ManifestFormat.normalizeTestRef(exact512)).hasSize(512);
        assertThatThrownBy(() -> ManifestFormat.normalizeTestRef("a".repeat(513)))
                .isInstanceOf(IllegalArgumentException.class);
        String multibyteOver = "é".repeat(257); // 514 UTF-8 bytes
        assertThatThrownBy(() -> ManifestFormat.normalizeTestRef(multibyteOver))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> ManifestFormat.normalizeTestRef(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestFormat.normalizeTestRef("   ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestFormat.normalizeTestRef("a\nb")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestFormat.normalizeTestRef("a\u202eb")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestFormat.normalizeTestRef("org.example.ACME-T-0001.test()"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestFormat.normalizeTestRef("org.example.ACME-TC-UNIT-0001.test()"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestFormat.normalizeTestRef("org.example.ACME-TC-0001.test()"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(ManifestFormat.containsLedgerId("see ACME-I-0001")).isTrue();
        assertThat(ManifestFormat.containsLedgerId("see ACME-TC-UNIT-0001")).isTrue();
        assertThat(ManifestFormat.containsLedgerId("see ACME-TC-SEC_API-42")).isTrue();
        assertThat(ManifestFormat.containsLedgerId("plain text")).isFalse();
        assertThat(ManifestFormat.containsLedgerId(null)).isFalse();
    }

    @Test
    @DisplayName("case_kind, priority, QA prose preservation of ledger IDs, and message masking match the server contracts")
    void sanitizationAndClipping() {
        assertThatThrownBy(() -> ManifestFormat.normalizeCaseKind(null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("required");
        assertThatThrownBy(() -> ManifestFormat.normalizeCaseKind("   ")).isInstanceOf(IllegalArgumentException.class);
        assertThat(ManifestFormat.normalizeCaseKind(" IT_DB ")).isEqualTo("IT_DB");
        assertThatThrownBy(() -> ManifestFormat.normalizeCaseKind("unit"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestFormat.normalizeCaseKind("1BAD"))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(ManifestFormat.normalizePriority(null)).isNull();
        assertThat(ManifestFormat.normalizePriority("   ")).isNull();
        assertThat(ManifestFormat.normalizePriority(" P1 ")).isEqualTo("P1");
        assertThat(ManifestFormat.normalizePriority("P2")).isEqualTo("P2");
        assertThat(ManifestFormat.normalizePriority("P3")).isEqualTo("P3");
        assertThatThrownBy(() -> ManifestFormat.normalizePriority("P4"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestFormat.normalizePriority("p1"))
                .isInstanceOf(IllegalArgumentException.class);

        // QA prose preserves ledger IDs while stripping disallowed control/Bidi chars
        assertThat(ManifestFormat.sanitizeQaSingleLine("  Verify ACME-S-0001\nand\tACME-TC-UNIT-0002\u202E  ", 300))
                .isEqualTo("Verify ACME-S-0001 and ACME-TC-UNIT-0002");
        assertThat(ManifestFormat.sanitizeQaSingleLine(null, 300)).isNull();
        assertThat(ManifestFormat.sanitizeQaSingleLine("  \u0000\u202E  ", 300)).isNull();

        assertThat(ManifestFormat.sanitizeQaMultiLine("Line 1 ACME-I-0005\r\n\tStep 2\u202E", 2000))
                .isEqualTo("Line 1 ACME-I-0005\n\tStep 2");
        assertThat(ManifestFormat.sanitizeQaMultiLine(null, 2000)).isNull();
        assertThat(ManifestFormat.sanitizeQaMultiLine("  \u0000  ", 2000)).isNull();

        assertThat(ManifestFormat.maskLedgerIds("fix ACME-I-0001, STUDIO-ADR-0012, ACME-TC-E2E-0003"))
                .isEqualTo("fix [id], [id], [id]");
        assertThat(ManifestFormat.maskLedgerIds(null)).isNull();

        String ansiMultiline = "\n  \n\u001B[31mAssertionError: expected 1 for ACME-TC-UNIT-0007\u001B[0m\n\tat CartTest.java:42\n";
        assertThat(ManifestFormat.sanitizeMessage(ansiMultiline)).isEqualTo("AssertionError: expected 1 for [id]");
        assertThat(ManifestFormat.sanitizeMessage("   \n\t\n")).isNull();
        assertThat(ManifestFormat.sanitizeMessage(null)).isNull();
        assertThat(ManifestFormat.sanitizeMessage("\u0000\u200B")).isNull();

        String longSurrogates = "\uD83D\uDE00".repeat(2005);
        String clipped = ManifestFormat.sanitizeMessage(longSurrogates);
        assertThat(clipped).isNotNull();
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
    @DisplayName("Tag normalization deduplicates, sorts, and rejects null, blank, comma, ledger-ID, count, and joined length violations")
    void tagNormalization() {
        assertThat(ManifestFormat.normalizeTags(List.of("slow", "api", "slow", "cafe\u0301")))
                .containsExactly("api", "café", "slow");
        assertThat(ManifestFormat.normalizeTags(null)).isEmpty();
        assertThat(ManifestFormat.normalizeTags(List.of())).isEmpty();

        assertThatThrownBy(() -> ManifestFormat.normalizeTags(Arrays.asList("api", null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestFormat.normalizeTags(List.of("api", "")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestFormat.normalizeTags(List.of("api", "  ")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestFormat.normalizeTags(List.of("a,b")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestFormat.normalizeTags(List.of("ACME-T-0001")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestFormat.normalizeTags(List.of("ACME-TC-SEC-0001")))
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

        ResultFold rootMessage = new ResultFold("org.example.CartTest.rootMessage()");
        rootMessage.addInvocationAttempt("first", Outcome.FAIL, 1L, null);
        rootMessage.addAttempt(Outcome.FAIL, 1L, "root message");
        assertThat(rootMessage.toResult().message()).as("a message of the same severity fills a missing one")
                .isEqualTo("root message");

        assertThat(ManifestFormat.sanitizeFreeText(null, 10)).isNull();
        assertThat(ManifestFormat.sanitizeFreeText("   ", 10)).isNull();
        assertThat(ManifestFormat.sanitizeFreeText("\u0000\u200B", 10)).isNull();

        assertThatThrownBy(() -> new ResultEntry("k", Outcome.FAIL, true, 2, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ResultEntry("k", Outcome.PASS, true, 1, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ResultEntry("k", Outcome.PASS, false, 101, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ResultEntry("k", Outcome.PASS, false, 1, -1L, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @NullSource
    @DisplayName("An attempt or a result without an outcome is refused")
    void aMissingOutcomeIsRefused(@Nullable Outcome outcome) {
        ResultFold fold = new ResultFold("org.example.CartTest.noOutcome()");
        assertThatThrownBy(() -> fold.addAttempt(outcome, 1L, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ResultEntry("k", outcome, false, 1, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("JSON formatting preserves canonical v2 field order and escapes quotes, backslashes, and control characters")
    void jsonFormattingAndEscaping() {
        String header = ManifestFormat.formatHeader("tool \"a\"\\b", ManifestFormat.DEFAULT_TOOL_VERSION);
        assertThat(header).isEqualTo(
                "{\"format_version\":2,\"kind\":\"header\",\"tool\":\"tool \\\"a\\\"\\\\b\",\"tool_version\":\""
                        + ManifestFormat.DEFAULT_TOOL_VERSION + "\"}");

        CaseEntry c = new CaseEntry("SEC", "org.example.T.m()", "Check ACME-S-0001", "Verify guard",
                "User signed in", "1. Send request", "403 returned", "P1",
                "junit5", "src/test/java/T.java", List.of("b", "a"), true);
        assertThat(ManifestFormat.formatCase(c)).isEqualTo(
                "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"SEC\",\"test_ref\":\"org.example.T.m()\","
                        + "\"title\":\"Check ACME-S-0001\",\"purpose\":\"Verify guard\","
                        + "\"preconditions\":\"User signed in\",\"steps\":\"1. Send request\","
                        + "\"expected_result\":\"403 returned\",\"priority\":\"P1\",\"framework\":\"junit5\","
                        + "\"path\":\"src/test/java/T.java\",\"tags\":[\"a\",\"b\"],\"disabled\":true}");

        // Fallback title=testRef and purpose=title when blank
        CaseEntry minimal = new CaseEntry("UNIT", "org.example.T.minimal()", null, null, "junit5", null, null, false);
        assertThat(minimal.caseKind()).isEqualTo("UNIT");
        assertThat(minimal.title()).isEqualTo("org.example.T.minimal()");
        assertThat(minimal.purpose()).isEqualTo("org.example.T.minimal()");

        ResultEntry r = new ResultEntry("org.example.T.m()", Outcome.PASS, true, 2, 12L, "err \"x\"");
        assertThat(ManifestFormat.formatResult(r)).isEqualTo(
                "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"org.example.T.m()\",\"outcome\":\"PASS\","
                        + "\"flaky\":true,\"attempts\":2,\"duration_ms\":12,\"message\":\"err \\\"x\\\"\"}");

        StringBuilder escaped = new StringBuilder();
        ManifestFormat.appendJsonString(escaped, "a\b\f\n\r\t\u0001z");
        assertThat(escaped.toString()).isEqualTo("\"a\\b\\f\\n\\r\\t\\u0001z\"");
    }

    @Test
    @DisplayName("SafeFileWriter writes atomically and rejects UNC, mixed-slash UNC, device, reserved names, directories, and junctions/symlinks")
    void safeFileWriterGuards() throws Exception {
        Path out = tmp.resolve("nested/sub/results.ndjson");
        SafeFileWriter.writeLinesAtomically(out.toString(), List.of("{\"format_version\":2,\"kind\":\"header\"}"));
        assertThat(Files.readString(out, StandardCharsets.UTF_8))
                .isEqualTo("{\"format_version\":2,\"kind\":\"header\"}\n");

        SafeFileWriter.writeLinesAtomically(out.toString(), List.of("{\"format_version\":2,\"kind\":\"header\",\"tool\":\"v2\"}"));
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
        for (String name : List.of("CONIN$", "conout$.ndjson", "COM0", "lpt0.txt", "COM¹.ndjson", "LPT³", "NUL:stream",
                "out.ndjson:hidden", "out.ndjson:$DATA", "dir:stream/out.ndjson", "CLOCK$", "clock$.ndjson",
                "clock$ .ndjson/out.ndjson")) {
            // built as text: Windows refuses to make a Path of a name with a colon at all ('/' separates on every system)
            assertThatThrownBy(() -> SafeFileWriter.validateOutputPath(tmp + "/" + name)).as(name)
                    .isInstanceOf(IOException.class);
        }
        for (int control : new int[] { 0x061C, 0x200E, 0x200F, 0x202A, 0x202B, 0x202C, 0x202D, 0x202E, 0x2066, 0x2067,
                0x2068, 0x2069 }) {
            String mark = Character.toString(control);
            for (String name : List.of(mark + "out.ndjson", "out" + mark + "nosjdn.txt", "out.ndjson" + mark, mark + "/out.ndjson")) {
                assertThatThrownBy(() -> SafeFileWriter.validateOutputPath(tmp + "/" + name))
                        .as("U+%04X in %s", control, name).isInstanceOf(IOException.class)
                        .hasMessageContaining("text direction control");
            }
        }
        for (String prefixed : List.of("\\??\\C:\\out.ndjson", "/??/UNC/host/share/out.ndjson")) {
            assertThatThrownBy(() -> SafeFileWriter.validateOutputPath(prefixed)).as(prefixed).isInstanceOf(IOException.class);
        }
        assertThat(SafeFileWriter.validateOutputPath(tmp.resolve("COM10.ndjson").toString()).getFileName().toString())
                .isEqualTo("COM10.ndjson");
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
                regularFileAsParent.resolve("child.ndjson").toString(), List.of("{\"format_version\":2,\"kind\":\"header\"}")))
                .isInstanceOf(IOException.class);

        Path realTargetDir = Files.createDirectories(tmp.resolve("real-target"));
        Path linkDir = tmp.resolve("linked-dir");
        DirectoryLinks.createDirectoryLink(linkDir, realTargetDir);
        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(
                linkDir.resolve("escaped.ndjson").toString(), List.of("{\"format_version\":2,\"kind\":\"header\"}")))
                .isInstanceOf(IOException.class);
        assertThat(realTargetDir.resolve("escaped.ndjson")).doesNotExist();
        // a parent step back out of the link is refused too, though the normalized path holds no link
        String steppedOut = linkDir + "/../stepped.ndjson";
        assertThatThrownBy(() -> SafeFileWriter.validateOutputPath(steppedOut)).isInstanceOf(IOException.class)
                .hasMessageContaining("step back out");
        String steppedOutOfAFile = regularFileAsParent + "/../stepped.ndjson";
        assertThatThrownBy(() -> SafeFileWriter.validateOutputPath(steppedOutOfAFile)).isInstanceOf(IOException.class)
                .hasMessageContaining("step back out of a file");
        assertThat(SafeFileWriter.validateOutputPath(tmp.resolve("nested").resolve("..").resolve("plain.ndjson").toString()))
                .isEqualTo(tmp.resolve("plain.ndjson").toAbsolutePath().normalize());
    }

    @Test
    @DisplayName("SafeFileWriter preserves the primary write/move failure and attaches temp cleanup IOException as suppressed")
    void safeFileWriterPreservesPrimaryExceptionWhenCleanupFails() {
        Path out = tmp.resolve("cleanup-failure/results.ndjson");
        IOException primary = new IOException("primary atomic move failed");
        IOException cleanup = new IOException("cleanup temp delete failed");
        assertThatThrownBy(() -> SafeFileWriter.writeLinesAtomically(
                out.toString(),
                List.of("{\"format_version\":2,\"kind\":\"header\"}"),
                (_, _) -> {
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
