// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.Sha256;

/**
 * Deterministic version-1 canonical binary encoding and SHA-256 hashing of published work rule sets and project rule
 * compositions.
 *
 * <p>Grammar:
 * <ul>
 *   <li>{@code f(x) = <utf8 byte length in decimal> ':' <utf8 bytes>}, or {@code '-'} when {@code x} is null</li>
 *   <li>Integer {@code n} is encoded as {@code f(decimal without leading zeros)}</li>
 *   <li>List {@code xs} is encoded as {@code '[' <count> ']'} followed by {@code f(item)} for each item</li>
 *   <li>Rule = {@code 'R' f(rule_id) f(ver_no) f(level) f(role) f(kind_code) f(adr_ref) f(source_quote)
 *       f(overrides_rule_id) f(sort_order) list(phases in enum order) f(title) f(body)}</li>
 *   <li>Set = {@code 'VWR1' f(set_code) '[' <count> ']'} followed by rules ordered by
 *       {@code (sort_order asc, rule_id byte order)}</li>
 *   <li>Project = {@code 'VWP1' f(project_id) '[' <count> ']'} followed by each published set in effective order
 *       ({@code f(set_code) f(set_rev_no) f(set_sha256)})</li>
 * </ul>
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class WorkRuleCanonical {

    private static final byte[] SET_PREFIX = "VWR1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] PROJECT_PREFIX = "VWP1".getBytes(StandardCharsets.US_ASCII);
    private static final byte RULE_TAG = 'R';
    private static final byte NULL_MARKER = '-';
    private static final byte COLON = ':';
    private static final byte OPEN_BRACKET = '[';
    private static final byte CLOSE_BRACKET = ']';

    /** One immutable published rule version participating in a set revision. */
    public record RuleEntry(String ruleId, long verNo, WorkRuleLevel level, WorkRuleRole role, String kindCode,
            @Nullable String adrRef, @Nullable String sourceQuote, @Nullable String overridesRuleId, int sortOrder,
            List<WorkRulePhase> phases, String title, String body) {

        public RuleEntry {
            Objects.requireNonNull(ruleId, "ruleId");
            Objects.requireNonNull(level, "level");
            Objects.requireNonNull(role, "role");
            Objects.requireNonNull(kindCode, "kindCode");
            phases = WorkRulePhase.canonicalRequired(phases);
            Objects.requireNonNull(title, "title");
            Objects.requireNonNull(body, "body");
        }
    }

    /** One published set revision participating in a project revision. */
    public record SetEntry(String setCode, long setRevNo, String setSha256) {

        public SetEntry {
            Objects.requireNonNull(setCode, "setCode");
            Objects.requireNonNull(setSha256, "setSha256");
        }
    }

    /** Unsigned UTF-8 byte-order comparator for identifiers and set codes. */
    public static final Comparator<String> BYTE_ORDER = Comparator.comparing(
            s -> s.getBytes(StandardCharsets.UTF_8), Arrays::compareUnsigned);

    public static final Comparator<RuleEntry> RULE_ORDER = Comparator.comparingInt(RuleEntry::sortOrder)
            .thenComparing(RuleEntry::ruleId, BYTE_ORDER);

    /** Serializes a set revision to its canonical UTF-8 byte sequence. */
    public static byte[] setBytes(String setCode, List<RuleEntry> rules) {
        Objects.requireNonNull(setCode, "setCode");
        List<RuleEntry> sorted = new ArrayList<>(rules);
        sorted.sort(RULE_ORDER);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeAscii(out, SET_PREFIX);
        writeField(out, setCode);
        writeCount(out, sorted.size());
        for (RuleEntry rule : sorted) {
            out.write(RULE_TAG);
            writeField(out, rule.ruleId());
            writeLong(out, rule.verNo());
            writeField(out, rule.level().name());
            writeField(out, rule.role().name());
            writeField(out, rule.kindCode());
            writeField(out, rule.adrRef());
            writeField(out, rule.sourceQuote());
            writeField(out, rule.overridesRuleId());
            writeInt(out, rule.sortOrder());
            writeCount(out, rule.phases().size());
            for (WorkRulePhase phase : rule.phases()) {
                writeField(out, phase.name());
            }
            writeField(out, rule.title());
            writeField(out, rule.body());
        }
        return out.toByteArray();
    }

    /** Computes the SHA-256 digest of a set revision's canonical byte form. */
    public static Sha256 setHash(String setCode, List<RuleEntry> rules) {
        return Sha256.ofBytes(setBytes(setCode, rules));
    }

    /**
     * Serializes a project composition in its effective set order (global sets in byte order, linked sets in link
     * order, project set last; unpublished sets omitted).
     */
    public static byte[] projectBytes(String projectId, List<SetEntry> sets) {
        Objects.requireNonNull(projectId, "projectId");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeAscii(out, PROJECT_PREFIX);
        writeField(out, projectId);
        writeCount(out, sets.size());
        for (SetEntry set : sets) {
            writeField(out, set.setCode());
            writeLong(out, set.setRevNo());
            writeField(out, set.setSha256());
        }
        return out.toByteArray();
    }

    /** Computes the SHA-256 digest of a project composition's canonical byte form. */
    public static Sha256 projectHash(String projectId, List<SetEntry> sets) {
        return Sha256.ofBytes(projectBytes(projectId, sets));
    }

    /** Computes total canonical bytes across all sets in an effective ruleset for limit enforcement. */
    public static int totalCanonicalBytes(List<byte[]> setCanonicalBytes) {
        long total = 0;
        for (byte[] bytes : setCanonicalBytes) {
            total += bytes.length;
        }
        return total > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) total;
    }

    private static void writeField(ByteArrayOutputStream out, @Nullable String value) {
        if (value == null) {
            out.write(NULL_MARKER);
            return;
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        writeAscii(out, Integer.toString(bytes.length).getBytes(StandardCharsets.US_ASCII));
        out.write(COLON);
        out.writeBytes(bytes);
    }

    private static void writeLong(ByteArrayOutputStream out, long value) {
        writeField(out, Long.toString(value));
    }

    private static void writeInt(ByteArrayOutputStream out, int value) {
        writeField(out, Integer.toString(value));
    }

    private static void writeCount(ByteArrayOutputStream out, int count) {
        out.write(OPEN_BRACKET);
        writeAscii(out, Integer.toString(count).getBytes(StandardCharsets.US_ASCII));
        out.write(CLOSE_BRACKET);
    }

    private static void writeAscii(ByteArrayOutputStream out, byte[] ascii) {
        out.writeBytes(ascii);
    }
}
