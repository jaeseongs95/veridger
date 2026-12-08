// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.model.CriterionFields;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueCase;
import org.veridger.domain.model.IssueFields;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.SpecFields;
import org.veridger.domain.model.TaskFields;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.CanonicalPayload.Fields;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.Evidence;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.Patch;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.UtcInstant;

/** DOM-028 .. DOM-034: digests, limits, field sets, cursors, row limits, text normalisation and UTC time. */
class ValuesTest {

    @DisplayName("DOM-028: payload digest ignores order and nulls and sees every value")
    @Test
    void dom028_payloadDigestIgnoresOrderAndNullsAndSeesEveryValue() {
        Fields a = Fields.empty().text("id", "E2E-I-0001").text("reason", "because of the reason")
                .with("fields", Fields.empty().text("title", "t").text("severity", "P1"));
        Fields b = Fields.empty()
                .with("fields", Fields.empty().text("severity", "P1").text("title", "t"))
                .text("reason", "because of the reason").text("id", "E2E-I-0001");
        assertThat(CanonicalPayload.digest("save", a)).isEqualTo(CanonicalPayload.digest("save", a));
        assertThat(CanonicalPayload.digest("save", a)).isEqualTo(CanonicalPayload.digest("save", b));
        assertThat(CanonicalPayload.digest("save", a.text("branch", null))).isEqualTo(CanonicalPayload.digest("save", a));
        assertThat(CanonicalPayload.digest("save", a.text("reason", "another reason entirely")))
                .isNotEqualTo(CanonicalPayload.digest("save", a));
        assertThat(CanonicalPayload.digest("transition", a)).isNotEqualTo(CanonicalPayload.digest("save", a));
        assertThat(CanonicalPayload.digest("save", a.with("fields", Fields.empty().text("title", "t2"))))
                .isNotEqualTo(CanonicalPayload.digest("save", a));
        assertThat(CanonicalPayload.digest("x", Fields.empty().text("ab", "c")))
                .isNotEqualTo(CanonicalPayload.digest("x", Fields.empty().text("a", "bc")));
        assertThat(CanonicalPayload.digest("save", Fields.empty().text("id", "E2E-D-0001").text("v", "1")).hex())
                .isEqualTo(GOLDEN);
    }

    /** sha256 of {@code t4:save{k2:idt10:E2E-D-0001k1:vt1:1}}, computed independently with sha256sum. */
    private static final String GOLDEN = "700bad380a8773163a485424a6869901846cf6df8a7bd73b9bd477b2dad8f8df";

    @DisplayName("DOM-029: in-range text passes and out-of-range text fails VALIDATION_FAILED; Korean text counts characters")
    @Test
    void dom029_limitsAtTheBoundaries() {
        for (TextRule rule : new TextRule[] {TextRule.TITLE, TextRule.SYMPTOM, TextRule.ROOT_CAUSE, TextRule.SUMMARY,
                TextRule.ACCEPTANCE_CRITERIA, TextRule.PURPOSE, TextRule.SUCCESS_CONDITION, TextRule.ORIGIN_QUOTE,
                TextRule.CRITERION_TEXT, TextRule.OBSERVATION, TextRule.EVIDENCE, TextRule.SOURCE_QUOTE,
                TextRule.GRANT_NOTE}) {
            assertThat(rule.optional("x".repeat(rule.max()))).hasSize(rule.max());
            assertThat(rule.optional("가".repeat(rule.max()))).hasSize(rule.max());
            Expect.invalid(() -> rule.optional("x".repeat(rule.max() + 1)));
        }
        assertThat(TextRule.TITLE.max()).isEqualTo(300);
        assertThat(TextRule.SYMPTOM.max()).isEqualTo(4000);
        assertThat(TextRule.SUMMARY.max()).isEqualTo(4000);
        assertThat(TextRule.ACCEPTANCE_CRITERIA.max()).isEqualTo(4000);
        assertThat(TextRule.ORIGIN_QUOTE.max()).isEqualTo(2000);
        assertThat(TextRule.EVIDENCE.max()).isEqualTo(2000);
        assertThat(TextRule.GRANT_NOTE.max()).isEqualTo(500);
        Expect.invalid(() -> TextRule.TITLE.required(""));
        assertThat(TextRule.CHECK_REF.optional("   ")).isNull();
        assertThat(TextRule.CHECK_REF.optional(" run-1 ")).isEqualTo("run-1");
        assertThat(Sha256.of("b".repeat(64)).hex()).hasSize(64);
        for (String bad : List.of("b".repeat(63), "b".repeat(65), "B".repeat(64))) {
            Expect.invalid(() -> Sha256.of(bad));
        }
        Expect.invalid(() -> Evidence.of("https://x", "b".repeat(63)));
        // check_result requires check_ref
        Expect.invalid(() -> Deliverable.record(1L, DeliverableTarget.ISSUE, "E2E-I-0001", CodeValue.of("CODE_PATCH"),
                "ref-1", null, "summary", "  ", CheckResult.PASSED, null, null, AuthorId.OWNER, DomainFixtures.NOW));
    }

    private static ValidationIssue onlyIssue(Throwable failure) {
        assertThat(failure).isInstanceOf(ValidationException.class);
        List<ValidationIssue> issues = ((ValidationException) failure).issues();
        assertThat(issues).hasSize(1);
        return issues.get(0);
    }

    private static IssueCase observed(String observation, String evidence) {
        return IssueCase.observe(1L, IssueId.of("E2E-I-0001"), observation, evidence, null, DomainFixtures.NOW,
                AuthorId.OWNER, DomainFixtures.NOW);
    }

    @DisplayName("DOM-029: the shortest value, the blank value and the path of a limit failure")
    @Test
    void dom029_shortestBlankAndPathOfTheLimits() {
        assertThat(TextRule.TITLE.required("x")).isEqualTo("x");
        assertThat(TextRule.TITLE.required("x".repeat(300))).hasSize(300);
        ValidationIssue tooLong = onlyIssue(Expect.invalid(() -> TextRule.TITLE.required("x".repeat(301))));
        assertThat(tooLong.path()).isEqualTo("title");
        assertThat(tooLong.reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
        assertThat(tooLong.reasonArgs()).containsExactly("300");
        for (String empty : new String[] {"", "   "}) {
            ValidationIssue blank = onlyIssue(Expect.invalid(() -> TextRule.TITLE.required(empty)));
            assertThat(blank.path()).isEqualTo("title");
            assertThat(blank.reason()).isEqualTo(ValidationReason.REQUIRED);
        }
        // Korean and supplementary characters count as one character each, not as bytes or UTF-16 units
        assertThat(TextRule.TITLE.required("가".repeat(300))).hasSize(300);
        String emoji = new String(Character.toChars(0x1F600));
        assertThat(TextRule.TITLE.required(emoji.repeat(300)).codePointCount(0, emoji.repeat(300).length()))
                .isEqualTo(300);
        Expect.invalid(() -> TextRule.TITLE.required("가".repeat(301)));
        Expect.invalid(() -> TextRule.TITLE.required(emoji.repeat(301)));

        assertThat(observed("x", null).observation()).isEqualTo("x");
        assertThat(observed("x".repeat(4000), null).observation()).hasSize(4000);
        ValidationIssue observationTooLong = onlyIssue(Expect.invalid(() -> observed("x".repeat(4001), null)));
        assertThat(observationTooLong.path()).isEqualTo("observation");
        assertThat(observationTooLong.reasonArgs()).containsExactly("4000");
        for (String empty : new String[] {"", "   ", null}) {
            ValidationIssue blank = onlyIssue(Expect.invalid(() -> observed(empty, null)));
            assertThat(blank.path()).isEqualTo("observation");
            assertThat(blank.reason()).isEqualTo(ValidationReason.REQUIRED);
        }

        assertThat(observed("o", "e").evidence()).isEqualTo("e");
        assertThat(observed("o", "e".repeat(2000)).evidence()).hasSize(2000);
        ValidationIssue evidenceTooLong = onlyIssue(Expect.invalid(() -> observed("o", "e".repeat(2001))));
        assertThat(evidenceTooLong.path()).isEqualTo("evidence");
        assertThat(evidenceTooLong.reasonArgs()).containsExactly("2000");
        assertThat(observed("o", "  ").evidence()).as("blank optional evidence is absent").isNull();
        for (TextRule quote : new TextRule[] {TextRule.ORIGIN_QUOTE, TextRule.SOURCE_QUOTE}) {
            assertThat(quote.optional("q".repeat(2000))).hasSize(2000);
            assertThat(onlyIssue(Expect.invalid(() -> quote.optional("q".repeat(2001)))).path())
                    .isEqualTo(quote.path());
        }
        assertThat(TextRule.GRANT_NOTE.optional("n".repeat(500))).hasSize(500);
        assertThat(onlyIssue(Expect.invalid(() -> TextRule.GRANT_NOTE.optional("n".repeat(501)))).path())
                .isEqualTo("grant_note");
        // evidence_sha256: 63 and 65 characters and upper case are refused with the path of the digest
        for (String bad : List.of("b".repeat(63), "b".repeat(65), "B".repeat(64))) {
            assertThat(onlyIssue(Expect.invalid(() -> Sha256.of(bad))).path()).isEqualTo("sha256");
        }
    }

    private static Patch<String> set(String v) {
        return Patch.set(v);
    }

    private static Patch<String> none() {
        return Patch.absent();
    }

    @DisplayName("DOM-030: create needs required fields and edit needs at least one")
    @Test
    void dom030_createNeedsRequiredFieldsAndEditNeedsAtLeastOne() {
        IssueFields complete = IssueFields.of(set("e2e"), set("title"), set("PROCESS"), set("P2"), set("symptom"),
                set("cause"), none());
        Issue created = Issue.open(IssueId.of("E2E-I-0001"), complete, DomainFixtures.NOW);
        assertThat(created.version()).isZero();
        assertThat(created.caseSeq()).isZero();
        assertThat(created.status().name()).isEqualTo("OPEN");
        for (IssueFields missing : List.of(
                IssueFields.of(none(), set("t"), set("A"), set("P1"), set("s"), set("c"), none()),
                IssueFields.of(set("e2e"), none(), set("A"), set("P1"), set("s"), set("c"), none()),
                IssueFields.of(set("e2e"), set("t"), set("A"), set("P1"), none(), set("c"), none()),
                IssueFields.of(set("e2e"), set("t"), set("A"), set("P1"), set("s"), none(), none()))) {
            Expect.invalid(missing::requireCreatable);
        }
        IssueFields empty = IssueFields.of(none(), none(), none(), none(), none(), none(), none());
        Expect.invalid(empty::requireEditable);
        IssueFields titleOnly = IssueFields.of(none(), set("new"), none(), none(), none(), none(), none());
        assertThat(titleOnly.requireEditable()).isSameAs(titleOnly);
        Issue edited = created.edited(titleOnly, DomainFixtures.NOW.plusSeconds(1));
        assertThat(edited.title()).isEqualTo("new");
        assertThat(edited.symptom()).isEqualTo("symptom");
        assertThat(edited.updatedAt()).isEqualTo(DomainFixtures.NOW.plusSeconds(1));
        IssueFields clearOwner = IssueFields.of(none(), none(), none(), none(), none(), none(), set(""));
        assertThat(created.edited(clearOwner, DomainFixtures.NOW).ownerActorId()).isNull();
        Expect.invalid(() -> IssueFields.of(none(), set("  "), none(), none(), none(), none(), none()));
        Expect.failsWith(TrustCode.AUTHOR_ID_FORMAT,
                () -> IssueFields.of(none(), none(), none(), none(), none(), none(), set("nobody")));

        SpecFields specFields = SpecFields.of(set("e2e"), none(), set("Script Draft"), set("summary"),
                set("reviewed"), set("P1"), none(), none(), none());
        Spec createdSpec = Spec.create(SpecId.of("E2E-S-0001"), specFields, DomainFixtures.NOW);
        assertThat(createdSpec.status().name()).isEqualTo("PLANNED");
        Expect.invalid(() -> SpecFields.of(none(), none(), set("x"), none(), none(), none(), none(), none(), none())
                .requireCreatable());
        Expect.invalid(() -> SpecFields.of(none(), none(), none(), none(), none(), none(), none(), none(), none())
                .requireEditable());

        TaskFields task = TaskFields.of(set("e2e"), set("t"), set("p"), set("s"), none(), set(""), none());
        assertThat(task.requireCreatable().originRef().orElse("unset")).isNull();
        Expect.invalid(() -> TaskFields.of(set("e2e"), set("t"), none(), set("s"), none(), none(), none())
                .requireCreatable());
        CriterionFields criterion = CriterionFields.of(set("e2e"), set("1.0"), none(), none(), set("C1"), set("text"));
        assertThat(criterion.requireCreatable()).isSameAs(criterion);
        Expect.invalid(() -> CriterionFields.of(none(), none(), none(), none(), none(), none()).requireEditable());

        assertThat(IssueFields.class.getRecordComponents()).extracting("name").containsExactly("projectId",
                "title", "category", "severity", "symptom", "rootCause", "ownerActorId");
        assertThat(SpecFields.class.getRecordComponents()).extracting("name").containsExactly("projectId", "parentId",
                "title", "summary", "acceptanceCriteria", "priority", "ownerActorId", "originRef", "originQuote");
        assertThat(TaskFields.class.getRecordComponents()).extracting("name").containsExactly("projectId", "title",
                "purpose", "successCondition", "ownerActorId", "originRef", "originQuote");
        assertThat(CriterionFields.class.getRecordComponents()).extracting("name").containsExactly("projectId",
                "milestone", "milestoneId", "goalLabel", "code", "criterionText");
    }

    @DisplayName("DOM-031: cursors round trip and detect damage")
    @Test
    void dom031_cursorsRoundTripAndDetectDamage() {
        PageCursor cursor = new PageCursor(PageCursor.Kind.ISSUES, "2026-11-05T10:00:00Z", "E2E-I-0042");
        String token = cursor.encode();
        assertThat(PageCursor.decode(token, PageCursor.Kind.ISSUES)).isEqualTo(cursor);
        assertThat(token).doesNotContain("E2E-I").doesNotContain("ISSUES");
        PageCursor noKey = new PageCursor(PageCursor.Kind.HISTORY, null, "17");
        assertThat(PageCursor.decode(noKey.encode(), PageCursor.Kind.HISTORY)).isEqualTo(noKey);
        Expect.invalid(() -> PageCursor.decode(token, PageCursor.Kind.TASKS));
        Expect.invalid(() -> PageCursor.decode("%%%not-base64%%%", PageCursor.Kind.ISSUES));
        Expect.invalid(() -> PageCursor.decode(token.substring(0, token.length() - 3), PageCursor.Kind.ISSUES));
        Expect.invalid(() -> PageCursor.decode(token.substring(0, 5) + "x" + token.substring(6),
                PageCursor.Kind.ISSUES));
        Expect.invalid(() -> PageCursor.decode("", PageCursor.Kind.ISSUES));
        Expect.invalid(() -> PageCursor.decode(null, PageCursor.Kind.ISSUES));
        Expect.invalid(() -> new PageCursor(PageCursor.Kind.ISSUES, "a\nb", "x"));
    }

    @DisplayName("DOM-032: max rows")
    @Test
    void dom032_maxRows() {
        assertThat(MaxRows.of(1).value()).isEqualTo(1);
        assertThat(MaxRows.of(1000).value()).isEqualTo(1000);
        assertThat(MaxRows.of((byte) 5).value()).isEqualTo(5);
        assertThat(MaxRows.of((short) 10).value()).isEqualTo(10);
        assertThat(MaxRows.of(25L).value()).isEqualTo(25);
        assertThat(MaxRows.of(BigInteger.valueOf(50)).value()).isEqualTo(50);
        assertThat(MaxRows.of(new BigDecimal("50.00")).value()).isEqualTo(50);
        assertThat(MaxRows.of(50.0).value()).isEqualTo(50);
        assertThat(MaxRows.of(50.0f).value()).isEqualTo(50);
        assertThat(MaxRows.of(null)).isEqualTo(MaxRows.DEFAULT);
        assertThat(MaxRows.DEFAULT.value()).isEqualTo(50);
        for (Number outOfRange : new Number[] {
            0, -1, 1001, 0L, 1001L, 0.0, 1001.0, -5.0f, 1e20,
            BigInteger.ZERO, BigInteger.valueOf(1001),
            new BigInteger("18446744073709551666"),
            new BigInteger("-18446744073709551566"),
            BigDecimal.ZERO, new BigDecimal("1001"), new BigDecimal("1e100000")
        }) {
            ValidationIssue issue = onlyIssue(Expect.invalid(() -> MaxRows.of(outOfRange)));
            assertThat(issue.path()).isEqualTo("max_rows");
            assertThat(issue.reason()).as("out of range: %s", outOfRange).isEqualTo(ValidationReason.OUT_OF_RANGE);
        }
        Expect.invalid(() -> new MaxRows(0));
        Expect.invalid(() -> new MaxRows(1001));
        for (Number nonIntegral : new Number[] {
            50.5, 50.25f, Double.NaN, Float.NaN,
            Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
            Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
            new BigDecimal("50.000000000000000001"),
            new BigDecimal("1e-100000"),
            new AtomicInteger(50)
        }) {
            ValidationIssue issue = onlyIssue(Expect.invalid(() -> MaxRows.of(nonIntegral)));
            assertThat(issue.path()).isEqualTo("max_rows");
            assertThat(issue.reason()).as("non-integral: %s", nonIntegral).isEqualTo(ValidationReason.NOT_AN_INTEGER);
        }
    }

    @DisplayName("DOM-033: text normalisation")
    @Test
    void dom033_textNormalisation() {
        for (String blank : new String[] {"", "   ", null}) {
            assertThat(TextRule.SOURCE_QUOTE.optional(blank)).isNull();
            Expect.invalid(() -> TextRule.TITLE.required(blank));
        }
        assertThat(TextRule.TITLE.optional(" x ")).isEqualTo(" x ");
        assertThat(TextRule.EVIDENCE.optional(" x ")).isEqualTo("x");
        assertThat(Evidence.of("  ", null).provided()).isFalse();
        assertThat(Evidence.of("", null)).isEqualTo(Evidence.NONE);
        for (String blank : new String[] {"", "   ", "\t\n", "\u3000"}) {
            Evidence emptyAttachment = Evidence.of(null, null, blank);
            assertThat(emptyAttachment.provided()).as("blank attachmentId '%s'", blank).isFalse();
            assertThat(emptyAttachment.attachmentId()).isNull();
            assertThat(emptyAttachment).isEqualTo(Evidence.NONE);
            assertThat(new Evidence(null, null, blank)).isEqualTo(Evidence.NONE);
        }
        Evidence withAttachment = Evidence.of(null, null, "  att-42  ");
        assertThat(withAttachment.provided()).isTrue();
        assertThat(withAttachment.attachmentId()).isEqualTo("att-42");
        assertThat(Evidence.of("https://x", "   ").sha256()).isNull();
        assertThat(Evidence.of("https://x", "a".repeat(64)).sha256()).isEqualTo(Sha256.of("a".repeat(64)));
        CommonCode code = new CommonCode(CodeGroup.ISSUE_CATEGORY, CodeValue.of("DESIGN"), "설계", null, "설명", " ",
                25, CodeState.ACTIVE, null, AuthorId.OWNER);
        assertThat(code.direction()).as("no direction is the canonical order").isEqualTo(CodeDirection.CANONICAL);
        assertThat(code.nameEn()).isEqualTo("설계");
        assertThat(code.descriptionEn()).isEqualTo("설명");
        assertThat(ValidationCode.VALIDATION_FAILED.token()).isEqualTo("VALIDATION_FAILED");
    }

    @DisplayName("DOM-034: time input needs a zone and output ends in z")
    @Test
    void dom034_timeInputNeedsAZoneAndOutputEndsInZ() {
        UtcInstant z = UtcInstant.parse("t", "2026-11-05T10:00:00Z");
        UtcInstant offset = UtcInstant.parse("t", "2026-11-05T19:00:00+09:00");
        assertThat(offset).isEqualTo(z);
        assertThat(z.toString()).isEqualTo("2026-11-05T10:00:00Z").endsWith("Z");
        assertThat(offset.toString()).endsWith("Z");
        assertThat(UtcInstant.parse("t", "2026-11-05T10:00:00.123456Z").toString()).endsWith("Z");
        for (String bad : new String[] {"2026-11-05T10:00:00", "2026-11-05", "", "yesterday", null}) {
            Expect.invalid(() -> UtcInstant.parse("observed_at", bad));
        }
    }

    @DisplayName("HLP-001: sha256 has fixed vectors and is the attestation helper")
    @Test
    void hlp001_sha256HasFixedVectorsAndIsTheAttestationHelper() {
        assertThat(Sha256.ofText("abc").hex()).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThat(Sha256.ofBytes(new byte[0]).hex())
                .isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
        byte[] bytes = {0, 1, 2, (byte) 0xff};
        assertThat(Sha256.ofBytes(bytes).hex()).isEqualTo(org.veridger.attestation.Sha256Hex.of(bytes));
    }
}
