// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.context.support.DefaultMessageSourceResolvable;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationReason;

/**
 * What an error text is about, in the language of the reader. The texts of some codes begin with what was refused and which one
 * it was ("project demo not found"). The failure carries the name that the server uses, such as {@code work_rule_set}; its text
 * is the key that {@link #SUBJECT_KEYS} has for it in {@code messages/ledger-subjects}, which the message source resolves with the
 * rest of the text.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ErrorSubjects {

    /** The codes whose first argument is what the text is about. */
    private static final Set<ErrorCode> WITH_SUBJECT = Set.of(LookupCode.NOT_FOUND, ConflictCode.DUPLICATE_KEY,
            ConflictCode.CHANGED_SINCE_READ, ConflictCode.VERSION_CONFLICT, ConflictCode.CONCURRENT_MODIFICATION,
            TransitionCode.VERIFICATION_REQUIRED, TransitionCode.TESTS_INCOMPLETE, TransitionCode.CASES_NOT_RETURNED,
            TransitionCode.RULES_UNCHECKED, TransitionCode.COVERAGE_INCOMPLETE, TransitionCode.ITEMS_NOT_RETURNED,
            TrustCode.ATTESTATION_BINDING_MISMATCH);

    /** The reasons whose argument is a kind of record, which is named like a subject. */
    private static final Set<ValidationReason> OF_A_KIND = Set.of(ValidationReason.CANNOT_BE_SAVED,
            ValidationReason.HAS_NO_STATE, ValidationReason.HISTORY_KEY_UNREADABLE, ValidationReason.NOT_AN_EDITABLE_FIELD_OF);

    /**
     * The message key of each name that a subject has, the name with {@code _} for a space or {@code -}. Each key is written out,
     * so that a key that nothing names is seen.
     */
    static final Map<String, String> SUBJECT_KEYS = Map.ofEntries(
            Map.entry("adr", "subject.adr"),
            Map.entry("adr_link", "subject.adr_link"),
            Map.entry("arguments", "subject.arguments"),
            Map.entry("admin_session_family", "subject.admin_session_family"),
            Map.entry("admin_session_policy", "subject.admin_session_policy"),
            Map.entry("attachments", "subject.attachments"),
            Map.entry("ci_token", "subject.ci_token"),
            Map.entry("common_code", "subject.common_code"),
            Map.entry("criterion", "subject.criterion"),
            Map.entry("criterion_link", "subject.criterion_link"),
            Map.entry("default_project", "subject.default_project"),
            Map.entry("deliverable", "subject.deliverable"),
            Map.entry("deliverable_of", "subject.deliverable_of"),
            Map.entry("driver_registration", "subject.driver_registration"),
            Map.entry("grant", "subject.grant"),
            Map.entry("grant_preset", "subject.grant_preset"),
            Map.entry("history", "subject.history"),
            Map.entry("host_key", "subject.host_key"),
            Map.entry("host_key_label", "subject.host_key_label"),
            Map.entry("issue", "subject.issue"),
            Map.entry("issue_case", "subject.issue_case"),
            Map.entry("issue_relation", "subject.issue_relation"),
            Map.entry("issue_rule_link", "subject.issue_rule_link"),
            Map.entry("issue_spec", "subject.issue_spec"),
            Map.entry("issue_task", "subject.issue_task"),
            Map.entry("milestone", "subject.milestone"),
            Map.entry("oauth", "subject.oauth"),
            Map.entry("oauth_client", "subject.oauth_client"),
            Map.entry("oauth_setting", "subject.oauth_setting"),
            Map.entry("oauth_signing_key", "subject.oauth_signing_key"),
            Map.entry("oauth_token_family", "subject.oauth_token_family"),
            Map.entry("oauth_token_policy", "subject.oauth_token_policy"),
            Map.entry("oidc_trust", "subject.oidc_trust"),
            Map.entry("operationKey", "subject.operationKey"),
            Map.entry("passkey", "subject.passkey"),
            Map.entry("project", "subject.project"),
            Map.entry("project_attr_def", "subject.project_attr_def"),
            Map.entry("project_attribute", "subject.project_attribute"),
            Map.entry("project_code", "subject.project_code"),
            Map.entry("public_key", "subject.public_key"),
            Map.entry("rule", "subject.rule"),
            Map.entry("rule_ack", "subject.rule_ack"),
            Map.entry("rule_proposal", "subject.rule_proposal"),
            Map.entry("session", "subject.session"),
            Map.entry("session_grant", "subject.session_grant"),
            Map.entry("spec", "subject.spec"),
            Map.entry("spec_task", "subject.spec_task"),
            Map.entry("task", "subject.task"),
            Map.entry("test_case", "subject.test_case"),
            Map.entry("test_ingest", "subject.test_ingest"),
            Map.entry("test_plan", "subject.test_plan"),
            Map.entry("test_run", "subject.test_run"),
            Map.entry("test_scope", "subject.test_scope"),
            Map.entry("test_link", "subject.test_link"),
            Map.entry("purpose", "subject.purpose"),
            Map.entry("review_guidelines", "subject.review_guidelines"),
            Map.entry("item", "subject.item"),
            Map.entry("test_tag", "subject.test_tag"),
            Map.entry("tool", "subject.tool"),
            Map.entry("transaction", "subject.transaction"),
            Map.entry("verification", "subject.verification"),
            Map.entry("work_rule", "subject.work_rule"),
            Map.entry("work_rule_draft", "subject.work_rule_draft"),
            Map.entry("work_rule_proposal", "subject.work_rule_proposal"),
            Map.entry("work_rule_rev", "subject.work_rule_rev"),
            Map.entry("work_rule_set", "subject.work_rule_set"),
            Map.entry("work_rule_set_order", "subject.work_rule_set_order"),
            Map.entry("work_rule_set_project", "subject.work_rule_set_project"));

    /**
     * The arguments of the text of {@code code}: {@code args} as they are, except for a subject and for words of the product
     * ({@link ErrorPhrase}), which are texts of their own.
     */
    public static Object[] arguments(ErrorCode code, List<String> args) {
        // the second argument of what was not found is the id that the caller gave, except for the OAuth server itself
        Object[] arguments = code == LookupCode.NOT_FOUND && args.indexOf("oauth") != 0 ? args.toArray()
                : phrases(code.token(), args);
        if (WITH_SUBJECT.contains(code) && arguments.length > 0) {
            arguments[0] = subject(args.getFirst());
        }
        return arguments;
    }

    /** The arguments of the text of {@code reason}, translated as {@link #arguments} translates those of a code. */
    public static Object[] reasonArguments(ValidationReason reason, List<String> args) {
        Object[] arguments = phrases(reason.name(), args);
        if (OF_A_KIND.contains(reason) && arguments.length > 0 && arguments[0] instanceof String kind) {
            arguments[0] = subject(kind);
        }
        return arguments;
    }

    private static Object[] phrases(String scope, List<String> args) {
        return args.stream().map(argument -> ErrorPhrase.match(scope, argument)
                .<Object>map(phrase -> new DefaultMessageSourceResolvable(new String[] {phrase.messageKey()},
                        phrase.arguments().toArray(), argument))
                .orElse(argument)).toArray();
    }

    /** The subject that {@code name} is, or the name as it is when no subject has it. */
    private static Object subject(String name) {
        String key = SUBJECT_KEYS.get(name.replace(' ', '_').replace('-', '_'));
        return key == null ? name : new DefaultMessageSourceResolvable(new String[] {key}, name);
    }
}
