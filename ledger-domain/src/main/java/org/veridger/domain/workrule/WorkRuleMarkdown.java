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
    static final String ADR = "ADR";
    static final String HEADER_SUFFIX = " -->";
    /** What stands in front of every line of the text of an author. */
    static final String QUOTE = "> ";

    /** The words of the document in one language, which {@link #render} writes and {@link WorkRuleMarkdownReader} reads. */
    record Words(String document, String revision, String digest, String noRules, String level, String phases, String role,
            String kind, String overrides, String sourceQuote) {

        private static final Words EN = new Words("Work Rules", "Revision (rules_rev)", "Digest (rules_sha256)",
                "No active work rules.", "Level", "Phases", "Role", "Kind", "Overrides", "Source Quote");
        private static final Words KO = new Words("작업 규칙", "판(rules_rev)", "해시(rules_sha256)",
                "적용 중인 작업 규칙이 없습니다.", "강도", "시점", "역할", "분류", "대체(overrides)", "출처 인용");

        static Words of(String lang) {
            return Objects.equals(LANG_KO, lang) ? KO : EN;
        }
    }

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
            out.append(QUOTE).append(line).append('\n');
        }
    }

    private static void appendField(StringBuilder out, String name, String value) {
        out.append("- ").append(name).append(": `").append(value).append("`\n");
    }

    /**
     * Reads the rules back out of an exported document, in its order: what {@link #render} wrote, in either language. The
     * position of a rule in the document is its {@code sortOrder}, which the document does not hold.
     *
     * @param text a document with the header ({@link #hasHeader}), with LF line ends
     * @throws ValidationException WORK_RULES_EXPORT_DAMAGED naming the first line that an export does not have there
     */
    public static List<RuleRow> read(String text) {
        return new WorkRuleMarkdownReader(text).rules();
    }

    /** Renders the effective rules snapshot to deterministic Markdown text (LF, single trailing newline). */
    public static String render(Snapshot snapshot, @Nullable String lang) {
        String resolvedLang = parseLang(lang);
        Words words = Words.of(resolvedLang);
        String sha = snapshot.rulesSha256() == null ? "-" : snapshot.rulesSha256();
        StringBuilder out = new StringBuilder();
        out.append(HEADER_PREFIX)
                .append("project=").append(snapshot.projectId())
                .append(" rules_rev=").append(snapshot.rulesRev())
                .append(" rules_sha256=").append(sha)
                .append(" lang=").append(resolvedLang)
                .append(HEADER_SUFFIX).append('\n');
        out.append('\n');
        out.append("# ").append(words.document()).append(": ").append(snapshot.projectId()).append('\n');
        out.append('\n');
        appendField(out, words.revision(), Long.toString(snapshot.rulesRev()));
        appendField(out, words.digest(), sha);
        if (snapshot.rules().isEmpty()) {
            out.append('\n');
            out.append(words.noRules()).append('\n');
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
            appendField(out, words.level(), rule.level().name());
            appendField(out, words.phases(), WorkRulePhase.encode(rule.phases()));
            appendField(out, words.role(), rule.role().name());
            appendField(out, words.kind(), rule.kindCode());
            if (rule.adrRef() != null) {
                appendField(out, ADR, rule.adrRef());
            }
            if (rule.overridesRuleId() != null) {
                appendField(out, words.overrides(), rule.overridesRuleId());
            }
            out.append('\n');
            appendQuoted(out, rule.body());
            if (rule.sourceQuote() != null) {
                out.append('\n');
                out.append("#### ").append(words.sourceQuote()).append("\n\n");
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
        return line.flatMap(WorkRuleMarkdown::langOf);
    }

    /** The language that the header line {@code text} names, if it is one. */
    static Optional<String> langOf(String text) {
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
