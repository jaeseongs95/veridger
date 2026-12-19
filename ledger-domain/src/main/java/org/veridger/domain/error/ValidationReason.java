// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.error;

import java.util.Arrays;
import java.util.Objects;

/**
 * Why a value failed validation, as a closed set. A reason carries no sentence: the sentence is the
 * {@link java.text.MessageFormat} pattern under {@link #messageKey()} in the bundles {@code messages/ledger-reasons}
 * (English) and {@code messages/ledger-reasons_ko}; the data of the failure travels as the reason arguments of the
 * {@link ValidationIssue}, in the order of the placeholders {0}, {1} ... of the pattern.
 */
public enum ValidationReason {

    /** The value is missing or blank. */
    REQUIRED,
    /** {0} = the property that must be set as well. */
    REQUIRED_WHEN_SET,
    REQUIRED_WITH_SCOPE,
    REQUIRED_TO_EDIT,
    REQUIRED_FOR_CRITERION,
    REQUIRED_FOR_IMPORTED_OPERATIONS,
    /** {0} = the longest length in characters. */
    MUST_BE_AT_MOST_CHARS,
    /** {0} = the shortest, {1} = the longest length in characters. */
    MUST_BE_CHARS_RANGE,
    /** {0} = the shortest, {1} = the longest length in characters. */
    IMPORTED_ACTOR_ID_LENGTH,
    /** {0} = the fewest, {1} = the most items. */
    MUST_HOLD_ITEMS,
    /** {0} = the value that was given. */
    UNKNOWN_VALUE,
    NOT_A_VALID_POSITION,
    CURSOR_DAMAGED,
    CURSOR_OTHER_LIST,
    CURSOR_OTHER_FILTERS,
    NOT_AN_INTEGER,
    /** {0} = the lowest, {1} = the highest value. */
    OUT_OF_RANGE,
    NOT_ACTIVE_CODE,
    /** No argument: the text of the JSON library names internal classes, so it stays in the cause. */
    INVALID_JSON,
    /** The name is not an argument of the tool. */
    UNKNOWN_ARGUMENT,
    /** {0} = the JSON type the argument must have. */
    WRONG_TYPE,
    /** {0}, {1} = the two things of which exactly one is wanted. */
    MUST_BE_EXACTLY_ONE_OF,
    /** {0} = the status in which the property is set. */
    SET_EXACTLY_WHEN_STATUS_IS,
    /** {0} = the operation for which the property is set. */
    SET_EXACTLY_FOR,
    MUST_NOT_BE_THE_ISSUE_ITSELF,
    MUST_NOT_BE_THE_SPEC_ITSELF,
    /** {0} = the property it must differ from. */
    MUST_DIFFER_FROM,
    MUST_MENTION_A_FIELD,
    /** {0} = the operations the property exists for. */
    EXISTS_ONLY_FOR,
    NATIVE_ENTRY_NEEDS_DECLARED_AUTHOR,
    VERIFICATION_NEEDS_REVIEWER_CHANNEL,
    MUST_BE_AFTER_GRANT_TIME,
    /** {0} = the kind of entity. */
    HAS_NO_STATE,
    /** {0} = the format the text must match. */
    MUST_MATCH,
    /** {0} = the number of hex characters. */
    MUST_BE_LOWER_CASE_HEX,
    ISSUE_ID_FORMAT,
    ADR_ID_FORMAT,
    MUST_BE_POSITIVE,
    /** {0} = the longest length in characters: an id of a spec, task or criterion has 1 to {0} characters, no whitespace, no control character. */
    MUST_BE_ID,
    /** {0} = the id of the same kind that this id equals when the case is ignored (an import reports the later one). */
    ID_DIFFERS_ONLY_IN_CASE,
    MUST_NOT_BE_BLANK,
    /** The text starts or ends with white space where the field is stored stripped. */
    MUST_BE_TRIMMED,
    MUST_BE_UUID,
    MUST_BE_ISO_8601_INSTANT,
    MUST_NAME_A_SCOPE,
    /** {0} = the kind of entity. */
    CANNOT_BE_SAVED,
    /**
     * The {@code entity_id} of a composite history row does not name its records one way: it is not in the form the
     * ledger writes, or a delimiter inside an id leaves more than one reading. {0} = the kind of the history row.
     */
    HISTORY_KEY_UNREADABLE,
    /** {0} = the kind of entity. */
    NOT_AN_EDITABLE_FIELD_OF,
    MUST_NOT_BE_NEGATIVE,
    /** {0} = the prefix the id must start with. */
    MUST_START_WITH,
    /** {0} = the next id of the project: the number of an explicit id is at most the number of that id. */
    NUMBER_ABOVE_NEXT,
    /**
     * {0} = the canonical id of the same number. An explicit id of a save is written the way the server writes it: two strings
     * of one number would be two rows of one number.
     */
    ID_NOT_CANONICAL,
    /** The text is not an Ed25519 public key in X.509 DER form in base64 (what the hook command host-key prints). */
    MUST_BE_ED25519_PUBLIC_KEY,
    /** The author is the owner role {@code user:owner}: only sessions sign, so no key is registered for it. */
    MUST_BE_A_SESSION_AUTHOR,
    /** The text is meant as the block of the hook command host-key (server, public-key, fingerprint) but is not one. */
    MUST_BE_HOST_KEY_BLOCK,
    /** The fingerprint line of the pasted block is not the fingerprint of its public key. */
    KEY_BLOCK_FINGERPRINT_DIFFERS,
    /** {0} = the author the pasted block is for. */
    KEY_BLOCK_AUTHOR_DIFFERS,
    /** The defect is merged, through the chain of its merge targets, into itself (an import cannot order the rows). */
    MERGE_CHAIN_LOOPS,
    /** {0} = the number of stored relations of the code: their ends are kept under the direction it has, so it cannot change. */
    DIRECTION_IN_USE,
    /** {0} = the earlier deliverable id that shares the same target, kind, reference and location. */
    DUPLICATE_DELIVERABLE_KEY,
    /** An OAuth redirect URI must be an absolute https URI or a loopback http URI without a fragment. */
    OAUTH_REDIRECT_URI_INVALID,
    /** The requested OAuth redirect URI is well-formed but does not match any URI registered for the client. */
    OAUTH_REDIRECT_URI_NOT_REGISTERED,
    /** An OAuth authorization handoff is missing, expired, already used, or belongs to another owner. */
    OAUTH_HANDOFF_INVALID,
    /** The OAuth signing key is the active one, which signs the new access tokens; another key must take its place first. */
    OAUTH_KEY_ACTIVE,
    /** Not of the form {@code <PROJECT_CODE>-VER-<number>}. */
    VERIFICATION_ID_FORMAT,
    /** {0} = the number of the check item that failed: a record with a failed item cannot pass. */
    VERDICT_CONTRADICTS_ITEMS,
    /** {0} = the project the record is written for: every target belongs to it. */
    TARGET_IN_OTHER_PROJECT,
    /** {0} = the value that is listed twice. */
    LISTED_TWICE,
    /** A time that lies after the time the server records it. */
    MUST_NOT_BE_IN_FUTURE,
    /** A duration string that is not a positive integer with unit s, m, h, or d (e.g. 15m, 6h, 30d). */
    MUST_BE_DURATION,
    /** {0} = the field or value this value must strictly exceed. */
    MUST_EXCEED,
    /** Not a calendar date {@code YYYY-MM-DD}. */
    NOT_A_DATE,
    /** A system attribute that the program reads: its definition cannot be removed or change its form. */
    SYSTEM_ATTRIBUTE,
    /** {0} = the form of the id, such as {@code <PROJECT_CODE>-TC-<KIND_CODE>-<number>}. */
    TEST_ID_FORMAT,
    /** {0} = the most bytes of UTF-8 of a normalized test case runner reference. */
    TEST_KEY_TOO_LONG,
    /** {0} = the code point of a control or bidirectional character that a test case runner reference or selector holds. */
    TEST_KEY_CONTROL,
    /** A test case runner reference or selector names an id of the ledger. */
    TEST_KEY_LEDGER_ID,
    /** {0} = the code point of a disallowed control or bidirectional character in a test case text field. */
    TEST_TEXT_CONTROL,
    /** A {@code TEST_CASE_KIND} code must match {@code ^[A-Z][A-Z0-9_]{0,31}$}. */
    TEST_CASE_KIND_FORMAT,
    /** {0} = the milestone: the issue or task is not in it, so its test scope cannot be taken from that milestone. */
    TEST_SCOPE_MILESTONE,
    /** {0} = the case: it is not an active enabled member linked to the milestone. */
    TEST_CASE_NOT_IN_MILESTONE,
    /** {0} = the state of the waiver: only a requested waiver can be decided or withdrawn. */
    TEST_WAIVER_NOT_REQUESTED,
    /** The milestone has no active linked test cases yet. */
    TEST_MILESTONE_EMPTY,
    /** {0} = the run: the run key was used by that run with other results. */
    TEST_RUN_KEY_REUSED,
    /** {0} = the reference: two cases of one manifest have the same {@code test_ref} after normalization. */
    TEST_KEY_TWICE,
    /**
     * {0} = the cases not met yet that the change takes from the scope, {1} = the cases of the scope before it, {2} = the cases
     * left after it: a change would empty the test scope of an open issue or task or take cases from it that are not met.
     */
    TEST_SCOPE_REDUCED,
    /**
     * {0} = the case id, {1} = the active milestone name or id: an author or CI session cannot unlink, disable, retire,
     * or clear/mutate {@code test_ref} of an unmet case on a gated active milestone; pass the test or request a waiver.
     */
    TEST_CASE_UNMET_PROTECTED,
    /** {0} = the waiver: a waiver of the case is already asked or approved for the milestone. */
    TEST_WAIVER_STANDING,
    /** {0} = the case id: the waiver cannot be approved because the case is no longer active and enabled in the milestone. */
    TEST_WAIVER_CASE_INACTIVE,
    /**
     * {0} = what is wrong with an uploaded test file (a problem of the reader, such as {@code DOCTYPE}), {1} = its line (0 when no
     * line applies): the file was refused and nothing of it was published. Nothing of its content is named.
     */
    TEST_FILE_INVALID,
    /** Uploaded test files are kept with the attachments, and attachments are not enabled on this server. */
    TEST_INGEST_OFF,
    /** {0} = the state of the uploaded file or its run: it cannot take this step in that state. */
    TEST_INGEST_STATE,
    /** The redirect URI host of a dynamically registered client is not allowed by the redirect host allowlist. */
    OAUTH_DCR_HOST_NOT_ALLOWED,
    /** OAuth authorization and new registrations are currently paused by the owner. */
    OAUTH_PAUSED,
    /** The requested database setting is looser than the server configuration ceiling. */
    OAUTH_SETTING_ABOVE_CONFIG,
    /** An allowed redirect host must be an exact https hostname without wildcard, scheme, port, or path. */
    OAUTH_REDIRECT_HOST_INVALID,
    /** An OIDC issuer must be an absolute https URL without query or fragment. */
    CI_OIDC_ISSUER_HTTPS,
    /** A wildcard-only subject pattern requires at least one other claim rule. */
    CI_OIDC_POLICY_TOO_BROAD,
    /** Enabling test_sync requires at least one exact-match protected claim condition. */
    CI_OIDC_SYNC_REQUIRES_PROTECTED,
    /** An OIDC claim rule is invalid (empty claim name, invalid match mode, or invalid value). */
    CI_OIDC_CLAIM_RULE_INVALID,
    /** This sensitive owner change requires fresh step-up re-authentication. */
    REAUTH_REQUIRED,
    /** Not of the form {@code <SET_CODE>-R-<number of 4 or more digits>}. */
    WORK_RULE_ID_FORMAT,
    /** Not of the form {@code <SET_CODE>-P-<number of 4 or more digits>}. */
    WORK_RULE_PROPOSAL_ID_FORMAT,
    /** {0} = code group: codes in this closed system group cannot be added or deactivated. */
    CLOSED_CODE_GROUP,
    /** {0} = code: this code name is reserved as a structural link token and cannot be used in RELATION_KIND. */
    RESERVED_LINK_TOKEN,
    /** Enabling {@code rules_enforce=CHECK} requires {@code verification_required=Y}, and disabling it requires leaving CHECK. */
    RULES_CHECK_NEEDS_VERIFICATION,
    /** {0} = rule id: the rule is not applicable to the project. */
    WORK_RULE_NOT_APPLICABLE,
    /** {0} = set code: the rule set is not applicable to the project. */
    WORK_RULE_SET_NOT_APPLICABLE,
    /** {0} = rule id: the target rule does not belong to the target set. */
    WORK_RULE_WRONG_SET,
    /** {0} = rule id: overrides must target an existing published rule in a different set without forming a cycle. */
    WORK_RULE_OVERRIDE_INVALID,
    /** {0} = reason: the set operation is disallowed for this set kind or state. */
    WORK_RULE_SET_CONSTRAINT,
    /** {0} = proposal id: the proposal is no longer PENDING. */
    WORK_RULE_PROPOSAL_DECIDED,
    /** {0} = adr id: the referenced ADR does not exist (or does not belong to the project for a PROJECT set). */
    WORK_RULE_ADR_INVALID,
    /** Markdown format cannot be combined with phase, role, since_rev, or fields. */
    WORK_RULES_MARKDOWN_CONFLICT,
    /** {0} = rule id: an NA verification item that names a rule requires a non-blank actual reason. */
    WORK_RULE_NA_REASON_REQUIRED,
    /** An inactive project cannot be selected as the default project. */
    PROJECT_INACTIVE,
    /** {0} = the code point of a disallowed control, format, or invisible character. */
    CONTAINS_CONTROL_CHAR;

    private static final String PREFIX = "reason.";

    /** The key of the pattern in the reason bundles. */
    public String messageKey() {
        return PREFIX + name();
    }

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
