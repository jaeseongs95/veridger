// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.VisibleText;

/**
 * Deterministic Markdown renderer for a project's effective published work rules, shared by both MCP
 * {@code ledger_rules(format=markdown)} and {@code ledger-cli rules-export} so both produce byte-for-byte identical
 * UTF-8 (no BOM, LF, single trailing newline) output with no generation timestamp.
 *
 * <p>The headings of the document are the renderer's own. What an author wrote (the body and the source quote of a rule) is a
 * block quote, every line of it, so nothing in it reaches the structure around it: a heading stays inside the quote, and a code
 * fence or an HTML comment that is never closed ends with it. The text itself is not changed.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class WorkRuleMarkdown {

    public static final String LANG_EN = "en";
    public static final String LANG_KO = "ko";
    public static final String HEADER_PREFIX = "<!-- veridger:work-rules ";
    private static final String HEADER_SUFFIX = " -->";

    /** One rule rendered in effective set order then {@code (sort_order, rule_id)} order. */
    public record RuleRow(String ruleId, String setCode, long verNo, WorkRuleLevel level, List<WorkRulePhase> phases,
            WorkRuleRole role, String kindCode, int sortOrder, String title, String body, @Nullable String adrRef,
            @Nullable String sourceQuote, @Nullable String overridesRuleId) {

        public RuleRow {
            phases = List.copyOf(phases);
        }
    }

    /** Complete snapshot of a project's effective published rules for deterministic export. */
    public record Snapshot(String projectId, long rulesRev, @Nullable String rulesSha256,
            List<WorkRuleCanonical.SetEntry> composition, List<RuleRow> rules) {

        public Snapshot {
            composition = List.copyOf(composition);
            rules = List.copyOf(rules);
        }
    }

    /** Validates and normalizes the export language ({@code en} default, or {@code ko}). */
    public static String parseLang(@Nullable String raw) {
        String trimmed = VisibleText.text("lang", raw, false, true);
        if (trimmed == null) {
            return LANG_EN;
        }
        if (LANG_EN.equals(trimmed) || LANG_KO.equals(trimmed)) {
            return trimmed;
        }
        throw ValidationException.invalid("lang", ValidationReason.UNKNOWN_VALUE, List.of(LANG_EN, LANG_KO), trimmed);
    }

    /** A title on one line: a title stored before titles had to be one line keeps its line breaks out of the heading. */
    private static String oneLine(String title) {
        return VisibleText.normalize(title, true).replace('\n', ' ');
    }

    /** Appends the text of an author as a block quote, each of its lines unchanged behind {@code "> "}. */
    private static void appendQuoted(StringBuilder out, String text) {
        for (String line : VisibleText.normalize(text, true).split("\n", -1)) {
            out.append("> ").append(line).append('\n');
        }
    }

    /** Renders the effective rules snapshot to deterministic Markdown text (LF, single trailing newline). */
    public static String render(Snapshot snapshot, @Nullable String lang) {
        String resolvedLang = parseLang(lang);
        boolean ko = LANG_KO.equals(resolvedLang);
        String sha = snapshot.rulesSha256() == null ? "-" : snapshot.rulesSha256();
        StringBuilder out = new StringBuilder();
        out.append(HEADER_PREFIX)
                .append("project=").append(snapshot.projectId())
                .append(" rules_rev=").append(snapshot.rulesRev())
                .append(" rules_sha256=").append(sha)
                .append(" lang=").append(resolvedLang)
                .append(HEADER_SUFFIX).append('\n');
        out.append('\n');
        out.append(ko ? "# 작업 규칙: " : "# Work Rules: ").append(snapshot.projectId()).append('\n');
        out.append('\n');
        if (ko) {
            out.append("- 판(rules_rev): `").append(snapshot.rulesRev()).append("`\n");
            out.append("- 해시(rules_sha256): `").append(sha).append("`\n");
        } else {
            out.append("- Revision (rules_rev): `").append(snapshot.rulesRev()).append("`\n");
            out.append("- Digest (rules_sha256): `").append(sha).append("`\n");
        }
        if (snapshot.rules().isEmpty()) {
            out.append('\n');
            out.append(ko ? "적용 중인 작업 규칙이 없습니다.\n" : "No active work rules.\n");
            return out.toString();
        }
        String currentSet = null;
        for (RuleRow rule : snapshot.rules()) {
            if (!Objects.equals(currentSet, rule.setCode())) {
                currentSet = rule.setCode();
                out.append('\n');
                out.append("## ").append(currentSet).append('\n');
            }
            out.append('\n');
            out.append("### ").append(rule.ruleId()).append(" (v").append(rule.verNo()).append("): ")
                    .append(oneLine(rule.title())).append('\n');
            out.append('\n');
            out.append("- ").append(ko ? "강도" : "Level").append(": `").append(rule.level().name()).append("`\n");
            out.append("- ").append(ko ? "시점" : "Phases").append(": `")
                    .append(WorkRulePhase.encode(rule.phases())).append("`\n");
            out.append("- ").append(ko ? "역할" : "Role").append(": `").append(rule.role().name()).append("`\n");
            out.append("- ").append(ko ? "분류" : "Kind").append(": `").append(rule.kindCode()).append("`\n");
            if (rule.adrRef() != null) {
                out.append("- ADR: `").append(rule.adrRef()).append("`\n");
            }
            if (rule.overridesRuleId() != null) {
                out.append("- ").append(ko ? "대체(overrides)" : "Overrides").append(": `")
                        .append(rule.overridesRuleId()).append("`\n");
            }
            out.append('\n');
            appendQuoted(out, rule.body());
            if (rule.sourceQuote() != null) {
                out.append('\n');
                out.append(ko ? "#### 출처 인용\n\n" : "#### Source Quote\n\n");
                appendQuoted(out, rule.sourceQuote());
            }
        }
        return out.toString();
    }

    /** Renders the deterministic UTF-8 byte sequence (no BOM). */
    public static byte[] renderBytes(Snapshot snapshot, @Nullable String lang) {
        return render(snapshot, lang).getBytes(StandardCharsets.UTF_8);
    }

    /** Whether the bytes begin with a Veridger work-rules export header comment. */
    public static boolean hasHeader(byte @Nullable [] bytes) {
        return firstLine(bytes).map(line -> line.startsWith(HEADER_PREFIX) && line.endsWith(HEADER_SUFFIX))
                .orElse(false);
    }

    /** Extracts the {@code lang} token from an exported file's header comment, if present and valid. */
    public static Optional<String> headerLang(byte @Nullable [] bytes) {
        Optional<String> line = firstLine(bytes);
        if (line.isEmpty()) {
            return Optional.empty();
        }
        String text = line.orElseThrow();
        if (!text.startsWith(HEADER_PREFIX) || !text.endsWith(HEADER_SUFFIX)) {
            return Optional.empty();
        }
        String inner = text.substring(HEADER_PREFIX.length(), text.length() - HEADER_SUFFIX.length());
        for (String part : inner.split(" ")) {
            if (part.startsWith("lang=")) {
                String value = part.substring("lang=".length());
                if (LANG_EN.equals(value) || LANG_KO.equals(value)) {
                    return Optional.of(value);
                }
            }
        }
        return Optional.empty();
    }

    /** Returns the 1-based line number of the first byte difference between two UTF-8 documents, or 0 if equal. */
    public static int firstDiffLine(byte[] expected, byte[] actual) {
        if (Arrays.equals(expected, actual)) {
            return 0;
        }
        int line = 1;
        int min = Math.min(expected.length, actual.length);
        for (int i = 0; i < min; i++) {
            if (expected[i] != actual[i]) {
                return line;
            }
            if (expected[i] == '\n') {
                line++;
            }
        }
        return line;
    }

    private static Optional<String> firstLine(byte @Nullable [] bytes) {
        if (bytes == null || bytes.length == 0) {
            return Optional.empty();
        }
        int end = bytes.length;
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] == '\n' || bytes[i] == '\r') {
                end = i;
                break;
            }
        }
        try {
            String decoded = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, 0, end))
                    .toString();
            return Optional.of(decoded);
        } catch (CharacterCodingException invalid) {
            return Optional.empty();
        }
    }
}
