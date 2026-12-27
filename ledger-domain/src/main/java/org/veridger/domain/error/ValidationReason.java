// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.error;

import java.util.Arrays;
import java.util.Objects;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * Why a value failed validation, as a closed set. A reason carries no sentence: the sentence is the
 * {@link java.text.MessageFormat} pattern under {@link #messageKey()} in the bundles {@code messages/ledger-reasons}
 * (English) and {@code messages/ledger-reasons_ko}; the data of the failure travels as the reason arguments of the
 * {@link ValidationIssue}, in the order of the placeholders {0}, {1} ... of the pattern.
 */
@RequiredArgsConstructor
public enum ValidationReason {

    /** The value is missing or blank. */
    REQUIRED("reason.REQUIRED"),
    /** {0} = the property that must be set as well. */
    REQUIRED_WHEN_SET("reason.REQUIRED_WHEN_SET"),
    REQUIRED_WITH_SCOPE("reason.REQUIRED_WITH_SCOPE"),
    REQUIRED_TO_EDIT("reason.REQUIRED_TO_EDIT"),
    REQUIRED_FOR_IMPORTED_OPERATIONS("reason.REQUIRED_FOR_IMPORTED_OPERATIONS"),
    /** {0} = the longest length in characters. */
    MUST_BE_AT_MOST_CHARS("reason.MUST_BE_AT_MOST_CHARS"),
    /** {0} = the shortest, {1} = the longest length in characters. */
    MUST_BE_CHARS_RANGE("reason.MUST_BE_CHARS_RANGE"),
    /** {0} = the shortest, {1} = the longest length in characters. */
    IMPORTED_ACTOR_ID_LENGTH("reason.IMPORTED_ACTOR_ID_LENGTH"),
    /** {0} = the fewest, {1} = the most items. */
    MUST_HOLD_ITEMS("reason.MUST_HOLD_ITEMS"),
    /** {0} = the value that was given. */
    UNKNOWN_VALUE("reason.UNKNOWN_VALUE"),
    NOT_A_VALID_POSITION("reason.NOT_A_VALID_POSITION"),
    CURSOR_DAMAGED("reason.CURSOR_DAMAGED"),
    CURSOR_OTHER_LIST("reason.CURSOR_OTHER_LIST"),
    CURSOR_OTHER_FILTERS("reason.CURSOR_OTHER_FILTERS"),
    NOT_AN_INTEGER("reason.NOT_AN_INTEGER"),
    /** {0} = the lowest, {1} = the highest value. */
    OUT_OF_RANGE("reason.OUT_OF_RANGE"),
    NOT_ACTIVE_CODE("reason.NOT_ACTIVE_CODE"),
    /** No argument: the text of the JSON library names internal classes, so it stays in the cause. */
    INVALID_JSON("reason.INVALID_JSON"),
    /** The name is not an argument of the tool. */
    UNKNOWN_ARGUMENT("reason.UNKNOWN_ARGUMENT"),
    /** {0} = the JSON type the argument must have. */
    WRONG_TYPE("reason.WRONG_TYPE"),
    /** {0}, {1} = the two things of which exactly one is wanted. */
    MUST_BE_EXACTLY_ONE_OF("reason.MUST_BE_EXACTLY_ONE_OF"),
    /** {0} = the status in which the property is set. */
    SET_EXACTLY_WHEN_STATUS_IS("reason.SET_EXACTLY_WHEN_STATUS_IS"),
    /** {0} = the operation for which the property is set. */
    SET_EXACTLY_FOR("reason.SET_EXACTLY_FOR"),
    MUST_NOT_BE_THE_ISSUE_ITSELF("reason.MUST_NOT_BE_THE_ISSUE_ITSELF"),
    MUST_NOT_BE_THE_SPEC_ITSELF("reason.MUST_NOT_BE_THE_SPEC_ITSELF"),
    /** {0} = the property it must differ from. */
    MUST_DIFFER_FROM("reason.MUST_DIFFER_FROM"),
    /** {0} = the character or the text it must not contain. */
    MUST_NOT_CONTAIN("reason.MUST_NOT_CONTAIN"),
    MUST_MENTION_A_FIELD("reason.MUST_MENTION_A_FIELD"),
    /** {0} = the operations the property exists for. */
    EXISTS_ONLY_FOR("reason.EXISTS_ONLY_FOR"),
    NATIVE_ENTRY_NEEDS_DECLARED_AUTHOR("reason.NATIVE_ENTRY_NEEDS_DECLARED_AUTHOR"),
    VERIFICATION_NEEDS_REVIEWER_CHANNEL("reason.VERIFICATION_NEEDS_REVIEWER_CHANNEL"),
    MUST_BE_AFTER_GRANT_TIME("reason.MUST_BE_AFTER_GRANT_TIME"),
    /** {0} = the kind of entity. */
    HAS_NO_STATE("reason.HAS_NO_STATE"),
    /** {0} = the format the text must match. */
    MUST_MATCH("reason.MUST_MATCH"),
    /** {0} = the number of hex characters. */
    MUST_BE_LOWER_CASE_HEX("reason.MUST_BE_LOWER_CASE_HEX"),
    ISSUE_ID_FORMAT("reason.ISSUE_ID_FORMAT"),
    ADR_ID_FORMAT("reason.ADR_ID_FORMAT"),
    /** The id of a purpose does not have the form {@code <PROJECT_CODE>-P-NNNN}. */
    PURPOSE_ID_FORMAT("reason.PURPOSE_ID_FORMAT"),
    MUST_BE_POSITIVE("reason.MUST_BE_POSITIVE"),
    /** {0} = the longest length in characters: an id of a spec or task has 1 to {0} characters, no whitespace, no control character. */
    MUST_BE_ID("reason.MUST_BE_ID"),
    /** {0} = the id of the same kind that this id equals when the case is ignored (an import reports the later one). */
    ID_DIFFERS_ONLY_IN_CASE("reason.ID_DIFFERS_ONLY_IN_CASE"),
    MUST_NOT_BE_BLANK("reason.MUST_NOT_BE_BLANK"),
    /** The text starts or ends with white space where the field is stored stripped. */
    MUST_BE_TRIMMED("reason.MUST_BE_TRIMMED"),
    MUST_BE_UUID("reason.MUST_BE_UUID"),
    MUST_BE_ISO_8601_INSTANT("reason.MUST_BE_ISO_8601_INSTANT"),
    MUST_NAME_A_SCOPE("reason.MUST_NAME_A_SCOPE"),
    /** {0} = the kind of entity. */
    CANNOT_BE_SAVED("reason.CANNOT_BE_SAVED"),
    /**
     * The {@code entity_id} of a composite history row does not name its records one way: it is not in the form the
     * ledger writes, or a delimiter inside an id leaves more than one reading. {0} = the kind of the history row.
     */
    HISTORY_KEY_UNREADABLE("reason.HISTORY_KEY_UNREADABLE"),
    /** {0} = the kind of entity. */
    NOT_AN_EDITABLE_FIELD_OF("reason.NOT_AN_EDITABLE_FIELD_OF"),
    MUST_NOT_BE_NEGATIVE("reason.MUST_NOT_BE_NEGATIVE"),
    /** {0} = the prefix the id must start with. */
    MUST_START_WITH("reason.MUST_START_WITH"),
    /** {0} = the next id of the project: the number of an explicit id is at most the number of that id. */
    NUMBER_ABOVE_NEXT("reason.NUMBER_ABOVE_NEXT"),
    /**
     * {0} = the canonical id of the same number. An explicit id of a save is written the way the server writes it: two strings
     * of one number would be two rows of one number.
     */
    ID_NOT_CANONICAL("reason.ID_NOT_CANONICAL"),
    /** The text is not an Ed25519 public key in X.509 DER form in base64 (what the hook command host-key prints). */
    MUST_BE_ED25519_PUBLIC_KEY("reason.MUST_BE_ED25519_PUBLIC_KEY"),
    /** The author is the owner role {@code user:owner}: only sessions sign, so no key is registered for it. */
    MUST_BE_A_SESSION_AUTHOR("reason.MUST_BE_A_SESSION_AUTHOR"),
    /** The text is meant as the block of the hook command host-key (server, public-key, fingerprint) but is not one. */
    MUST_BE_HOST_KEY_BLOCK("reason.MUST_BE_HOST_KEY_BLOCK"),
    /** The fingerprint line of the pasted block is not the fingerprint of its public key. */
    KEY_BLOCK_FINGERPRINT_DIFFERS("reason.KEY_BLOCK_FINGERPRINT_DIFFERS"),
    /** {0} = the fingerprint of the key: the one the owner read on the PC is another. */
    KEY_FINGERPRINT_DIFFERS("reason.KEY_FINGERPRINT_DIFFERS"),
    /** {0} = the author the pasted block is for. */
    KEY_BLOCK_AUTHOR_DIFFERS("reason.KEY_BLOCK_AUTHOR_DIFFERS"),
    /** The defect is merged, through the chain of its merge targets, into itself (an import cannot order the rows). */
    MERGE_CHAIN_LOOPS("reason.MERGE_CHAIN_LOOPS"),
    PARENT_CHAIN_LOOPS("reason.PARENT_CHAIN_LOOPS"),
    /** {0} = the number of stored relations of the code: their ends are kept under the direction it has, so it cannot change. */
    DIRECTION_IN_USE("reason.DIRECTION_IN_USE"),
    /** {0} = the earlier deliverable id that shares the same target, kind, reference and location. */
    DUPLICATE_DELIVERABLE_KEY("reason.DUPLICATE_DELIVERABLE_KEY"),
    /** An OAuth redirect URI must be an absolute https URI or a loopback http URI without a fragment. */
    OAUTH_REDIRECT_URI_INVALID("reason.OAUTH_REDIRECT_URI_INVALID"),
    /** The requested OAuth redirect URI is well-formed but does not match any URI registered for the client. */
    OAUTH_REDIRECT_URI_NOT_REGISTERED("reason.OAUTH_REDIRECT_URI_NOT_REGISTERED"),
    /** An OAuth authorization handoff is missing, expired, already used, or belongs to another owner. */
    OAUTH_HANDOFF_INVALID("reason.OAUTH_HANDOFF_INVALID"),
    /** The OAuth signing key is the active one, which signs the new access tokens; another key must take its place first. */
    OAUTH_KEY_ACTIVE("reason.OAUTH_KEY_ACTIVE"),
    /** Not of the form {@code <PROJECT_CODE>-VER-<number>}. */
    VERIFICATION_ID_FORMAT("reason.VERIFICATION_ID_FORMAT"),
    /** {0} = the number of the check item that failed: a record with a failed item cannot pass. */
    VERDICT_CONTRADICTS_ITEMS("reason.VERDICT_CONTRADICTS_ITEMS"),
    /** {0} = the project the record is written for: every target belongs to it. */
    TARGET_IN_OTHER_PROJECT("reason.TARGET_IN_OTHER_PROJECT"),
    /** {0} = the value that is listed twice. */
    LISTED_TWICE("reason.LISTED_TWICE"),
    /** A time that lies after the time the server records it. */
    MUST_NOT_BE_IN_FUTURE("reason.MUST_NOT_BE_IN_FUTURE"),
    /** {0} = the time that this time may equal but not precede. */
    MUST_NOT_BE_BEFORE("reason.MUST_NOT_BE_BEFORE"),
    /** {0} = the time that this time must be later than. */
    MUST_BE_AFTER("reason.MUST_BE_AFTER"),
    /** A duration string that is not a positive integer with unit s, m, h, or d (e.g. 15m, 6h, 30d). */
    MUST_BE_DURATION("reason.MUST_BE_DURATION"),
    /** {0} = the duration that this duration must be longer than. */
    MUST_EXCEED("reason.MUST_EXCEED"),
    /** Not a calendar date {@code YYYY-MM-DD}. */
    NOT_A_DATE("reason.NOT_A_DATE"),
    /** A system attribute that the program reads: its definition cannot be removed or change its form. */
    SYSTEM_ATTRIBUTE("reason.SYSTEM_ATTRIBUTE"),
    /** {0} = the form of the id, such as {@code <PROJECT_CODE>-TC-<KIND_CODE>-<number>}. */
    TEST_ID_FORMAT("reason.TEST_ID_FORMAT"),
    /** {0} = the most bytes of UTF-8 of a normalized test case runner reference. */
    TEST_KEY_TOO_LONG("reason.TEST_KEY_TOO_LONG"),
    /** A test case runner reference or selector names an id of the ledger. */
    TEST_KEY_LEDGER_ID("reason.TEST_KEY_LEDGER_ID"),
    /** A {@code TEST_CASE_KIND} code must match {@code ^[A-Z][A-Z0-9_]{0,31}$}. */
    TEST_CASE_KIND_FORMAT("reason.TEST_CASE_KIND_FORMAT"),
    /** {0} = the milestone: the issue or task is not in it, so its test scope cannot be taken from that milestone. */
    TEST_SCOPE_MILESTONE("reason.TEST_SCOPE_MILESTONE"),
    /** {0} = the case: it is not an active enabled member linked to the milestone. */
    TEST_CASE_NOT_IN_MILESTONE("reason.TEST_CASE_NOT_IN_MILESTONE"),
    /** The parts of a result name one part twice, or one of them is graver than the outcome of the result. */
    TEST_PARTS_DIFFER("reason.TEST_PARTS_DIFFER"),
    /** The milestone has no active linked test cases yet. */
    TEST_MILESTONE_EMPTY("reason.TEST_MILESTONE_EMPTY"),
    /** {0} = the run: the run key was used by that run with other results. */
    TEST_RUN_KEY_REUSED("reason.TEST_RUN_KEY_REUSED"),
    /** {0} = the name: two tests of one list have it. */
    TEST_KEY_TWICE("reason.TEST_KEY_TWICE"),
    /** {0} = the case number, {1}, {2} = the names of the two tests that carry it, {3} = the suite of the second one. */
    TEST_NUMBER_ON_TWO_TESTS("reason.TEST_NUMBER_ON_TWO_TESTS"),
    /** {0} = the case number, {1} = its kind, {2} = the kind that the class of the test declares. */
    TEST_KIND_DIFFERS("reason.TEST_KIND_DIFFERS"),
    /**
     * {0} = the first numbers with the names of their tests, {1} = how many more there are: no case of the project has them. A
     * number of another project is answered the same, so the answer does not tell whether it exists.
     */
    TEST_CASES_NOT_FOUND("reason.TEST_CASES_NOT_FOUND"),
    /** {0} = the first numbers with the names of their tests, {1} = how many more there are: their cases are retired. */
    TEST_CASES_RETIRED("reason.TEST_CASES_RETIRED"),
    /** {0} = the names of the first tests without a case number, {1} = how many more there are: the project refuses them. */
    TEST_CASE_ID_REQUIRED("reason.TEST_CASE_ID_REQUIRED"),
    /**
     * {0} = the cases of the test scope that are not met yet, {1} = the cases of the scope, {2} = the cases that the task would
     * keep: open work whose scope holds cases does not move to another project.
     */
    TEST_SCOPE_REDUCED("reason.TEST_SCOPE_REDUCED"),
    /** {0} = the cases or items that a reviewer asked back: work that owes them does not move to another project. */
    CASES_ASKED_BACK("reason.CASES_ASKED_BACK"),
    /** {0} = a case that a reviewer asks back although the work did not lose it before it was met, or has it again. */
    CASE_NOT_DROPPED("reason.CASE_NOT_DROPPED"),
    /** {0} = an item that a reviewer asks back although the text of the work did not lose it, or has it again. */
    ITEM_NOT_DROPPED("reason.ITEM_NOT_DROPPED"),
    /** {0} = the text of an item that a text holds twice: an item is known by its text, so each must differ. */
    DUPLICATE_ITEM("reason.DUPLICATE_ITEM"),
    /** {0} = an action that only the owner takes, at the admin console. */
    OWNER_ONLY("reason.OWNER_ONLY"),
    /** {0} = a case that the corrected return does not ask for. */
    CASE_NOT_ASKED_BACK("reason.CASE_NOT_ASKED_BACK"),
    /** The argument is about the test cases that a return of reported work asks back, and there is no such return. */
    ONLY_WITH_A_RETURN("reason.ONLY_WITH_A_RETURN"),
    /**
     * {0} = what is wrong with an uploaded test file (a problem of the reader, such as {@code DOCTYPE}), {1} = its line (0 when no
     * line applies): the file was refused and nothing of it was published. Nothing of its content is named.
     */
    TEST_FILE_INVALID("reason.TEST_FILE_INVALID"),
    /** Uploaded test files are kept with the attachments, and attachments are not enabled on this server. */
    TEST_INGEST_OFF("reason.TEST_INGEST_OFF"),
    /** {0} = the state of the uploaded file or its run: it cannot take this step in that state. */
    TEST_INGEST_STATE("reason.TEST_INGEST_STATE"),
    /** The redirect URI host of a dynamically registered client is not allowed by the redirect host allowlist. */
    OAUTH_DCR_HOST_NOT_ALLOWED("reason.OAUTH_DCR_HOST_NOT_ALLOWED"),
    /** OAuth authorization and new registrations are currently paused by the owner. */
    OAUTH_PAUSED("reason.OAUTH_PAUSED"),
    /** The requested database setting is looser than the server configuration ceiling. */
    OAUTH_SETTING_ABOVE_CONFIG("reason.OAUTH_SETTING_ABOVE_CONFIG"),
    /** An allowed redirect host must be an exact https hostname without wildcard, scheme, port, or path. */
    OAUTH_REDIRECT_HOST_INVALID("reason.OAUTH_REDIRECT_HOST_INVALID"),
    /** An OIDC issuer must be an absolute https URL without query or fragment. */
    CI_OIDC_ISSUER_HTTPS("reason.CI_OIDC_ISSUER_HTTPS"),
    /** A wildcard-only subject pattern requires at least one other claim rule that does not accept every value. */
    CI_OIDC_POLICY_TOO_BROAD("reason.CI_OIDC_POLICY_TOO_BROAD"),
    /** Enabling test_sync requires at least one exact-match protected claim condition. */
    CI_OIDC_SYNC_REQUIRES_PROTECTED("reason.CI_OIDC_SYNC_REQUIRES_PROTECTED"),
    /** An OIDC claim rule is invalid (empty claim name, invalid match mode, or invalid value). */
    CI_OIDC_CLAIM_RULE_INVALID("reason.CI_OIDC_CLAIM_RULE_INVALID"),
    /** This sensitive owner change requires fresh step-up re-authentication. */
    REAUTH_REQUIRED("reason.REAUTH_REQUIRED"),
    /** Not of the form {@code <SET_CODE>-R-<number of 4 or more digits>}. */
    WORK_RULE_ID_FORMAT("reason.WORK_RULE_ID_FORMAT"),
    /** Not of the form {@code <SET_CODE>-P-<number of 4 or more digits>}. */
    WORK_RULE_PROPOSAL_ID_FORMAT("reason.WORK_RULE_PROPOSAL_ID_FORMAT"),
    /** {0} = code group: codes in this closed system group cannot be added or deactivated. */
    CLOSED_CODE_GROUP("reason.CLOSED_CODE_GROUP"),
    /** {0} = code: this code name is reserved as a structural link token and cannot be used in RELATION_KIND. */
    RESERVED_LINK_TOKEN("reason.RESERVED_LINK_TOKEN"),
    /** Enabling {@code rules_enforce=CHECK} requires {@code verification_required=Y}, and disabling it requires leaving CHECK. */
    RULES_CHECK_NEEDS_VERIFICATION("reason.RULES_CHECK_NEEDS_VERIFICATION"),
    /** {0} = rule id: the rule is not applicable to the project. */
    WORK_RULE_NOT_APPLICABLE("reason.WORK_RULE_NOT_APPLICABLE"),
    /** {0} = set code: the rule set is not applicable to the project. */
    WORK_RULE_SET_NOT_APPLICABLE("reason.WORK_RULE_SET_NOT_APPLICABLE"),
    /** {0} = set code, {1} = the codes of the sets that apply: the shared set is not linked and not a set of all projects. */
    WORK_RULE_SET_NOT_LINKED("reason.WORK_RULE_SET_NOT_LINKED"),
    /** {0} = set code, {1} = the codes of the sets that apply: the set is retired. */
    WORK_RULE_SET_RETIRED("reason.WORK_RULE_SET_RETIRED"),
    /** {0} = rule id: the target rule does not belong to the target set. */
    WORK_RULE_WRONG_SET("reason.WORK_RULE_WRONG_SET"),
    /** {0} = rule id: overrides must target a published rule in a different set without forming a cycle. */
    WORK_RULE_OVERRIDE_INVALID("reason.WORK_RULE_OVERRIDE_INVALID"),
    /** {0} = reason: the set operation is disallowed for this set kind or state. */
    WORK_RULE_SET_CONSTRAINT("reason.WORK_RULE_SET_CONSTRAINT"),
    /** {0} = proposal id: the proposal is no longer PENDING. */
    WORK_RULE_PROPOSAL_DECIDED("reason.WORK_RULE_PROPOSAL_DECIDED"),
    /** {0} = adr id: the referenced ADR does not exist (or does not belong to the project for a PROJECT set). */
    WORK_RULE_ADR_INVALID("reason.WORK_RULE_ADR_INVALID"),
    /** Markdown format cannot be combined with phase, role, since_rev, or fields. */
    WORK_RULES_MARKDOWN_CONFLICT("reason.WORK_RULES_MARKDOWN_CONFLICT"),
    /** An exported rule document has a line that an export does not have there; args: the number of the line. */
    WORK_RULES_EXPORT_DAMAGED("reason.WORK_RULES_EXPORT_DAMAGED"),
    /** A rule document is larger than an import takes; args: the limit in bytes. */
    WORK_RULES_IMPORT_TOO_LARGE("reason.WORK_RULES_IMPORT_TOO_LARGE"),
    /** {0} = rule id: an NA verification item that names a rule requires a non-blank actual reason. */
    WORK_RULE_NA_REASON_REQUIRED("reason.WORK_RULE_NA_REASON_REQUIRED"),
    /** An inactive project cannot be selected as the default project. */
    PROJECT_INACTIVE("reason.PROJECT_INACTIVE"),
    /** The session holds live grants on the project: they are changed with the editor of its permissions, not granted anew. */
    PROJECT_HAS_GRANTS("reason.PROJECT_HAS_GRANTS"),
    /**
     * {0} = the code point ({@code U+XXXX}) of a control, format (bidirectional, zero-width), surrogate, unassigned or private-use
     * character, or of a line break or tab in a field of one line: the one reason of every human-entered text field.
     */
    CONTAINS_CONTROL_CHAR("reason.CONTAINS_CONTROL_CHAR");

    /** The key of the pattern in the reason bundles. */
    @Getter
    private final String messageKey;

    /**
     * The reason of a Jakarta Validation message template: {@code {reason.REQUIRED}} is {@link #REQUIRED}.
     *
     * @throws IllegalArgumentException when the template is not the key of a reason in braces
     */
    public static ValidationReason ofTemplate(String jakartaMessageTemplate) {
        return Arrays.stream(values())
                .filter(reason -> Objects.equals("{" + reason.messageKey() + "}", jakartaMessageTemplate))
                .findFirst().orElseThrow(() -> new IllegalArgumentException(
                        "not the template of a validation reason: " + jakartaMessageTemplate));
    }
}
