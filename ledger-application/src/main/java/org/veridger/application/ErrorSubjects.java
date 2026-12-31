// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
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
 * is the key of its {@link Subject} in {@code messages/ledger-subjects}, which the message source resolves with the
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
     * The subjects, each with the name that the server gives it (with {@code _} for a space or {@code -}) and its message key.
     * Each key is written out, so that a key that nothing names is seen.
     */
    @Getter(AccessLevel.PACKAGE)
    @RequiredArgsConstructor
    enum Subject {
        ADR("adr", "subject.adr"),
        ADR_LINK("adr_link", "subject.adr_link"),
        ARGUMENTS("arguments", "subject.arguments"),
        ADMIN_SESSION_FAMILY("admin_session_family", "subject.admin_session_family"),
        ADMIN_SESSION_POLICY("admin_session_policy", "subject.admin_session_policy"),
        ATTACHMENTS("attachments", "subject.attachments"),
        CI_TOKEN("ci_token", "subject.ci_token"),
        COMMON_CODE("common_code", "subject.common_code"),
        CRITERION("criterion", "subject.criterion"),
        CRITERION_LINK("criterion_link", "subject.criterion_link"),
        DEFAULT_PROJECT("default_project", "subject.default_project"),
        DELIVERABLE("deliverable", "subject.deliverable"),
        DELIVERABLE_OF("deliverable_of", "subject.deliverable_of"),
        DRIVER_REGISTRATION("driver_registration", "subject.driver_registration"),
        GRANT("grant", "subject.grant"),
        GRANT_PRESET("grant_preset", "subject.grant_preset"),
        HISTORY("history", "subject.history"),
        HOST_KEY("host_key", "subject.host_key"),
        HOST_KEY_LABEL("host_key_label", "subject.host_key_label"),
        ISSUE("issue", "subject.issue"),
        ISSUE_CASE("issue_case", "subject.issue_case"),
        ISSUE_RELATION("issue_relation", "subject.issue_relation"),
        ISSUE_RULE_LINK("issue_rule_link", "subject.issue_rule_link"),
        ISSUE_SPEC("issue_spec", "subject.issue_spec"),
        ISSUE_TASK("issue_task", "subject.issue_task"),
        MILESTONE("milestone", "subject.milestone"),
        OAUTH("oauth", "subject.oauth"),
        OAUTH_CLIENT("oauth_client", "subject.oauth_client"),
        OAUTH_SETTING("oauth_setting", "subject.oauth_setting"),
        OAUTH_SIGNING_KEY("oauth_signing_key", "subject.oauth_signing_key"),
        OAUTH_TOKEN_FAMILY("oauth_token_family", "subject.oauth_token_family"),
        OAUTH_TOKEN_POLICY("oauth_token_policy", "subject.oauth_token_policy"),
        OIDC_TRUST("oidc_trust", "subject.oidc_trust"),
        OPERATION_KEY("operationKey", "subject.operationKey"),
        PASSKEY("passkey", "subject.passkey"),
        PROJECT("project", "subject.project"),
        PROJECT_ATTR_DEF("project_attr_def", "subject.project_attr_def"),
        PROJECT_ATTRIBUTE("project_attribute", "subject.project_attribute"),
        PROJECT_CODE("project_code", "subject.project_code"),
        PUBLIC_KEY("public_key", "subject.public_key"),
        RULE("rule", "subject.rule"),
        RULE_ACK("rule_ack", "subject.rule_ack"),
        RULE_PROPOSAL("rule_proposal", "subject.rule_proposal"),
        SESSION("session", "subject.session"),
        SESSION_GRANT("session_grant", "subject.session_grant"),
        SPEC("spec", "subject.spec"),
        SPEC_TASK("spec_task", "subject.spec_task"),
        TASK("task", "subject.task"),
        TEST_CASE("test_case", "subject.test_case"),
        TEST_INGEST("test_ingest", "subject.test_ingest"),
        TEST_PLAN("test_plan", "subject.test_plan"),
        TEST_RUN("test_run", "subject.test_run"),
        TEST_SCOPE("test_scope", "subject.test_scope"),
        TEST_LINK("test_link", "subject.test_link"),
        PURPOSE("purpose", "subject.purpose"),
        REVIEW_GUIDELINES("review_guidelines", "subject.review_guidelines"),
        ITEM("item", "subject.item"),
        TEST_TAG("test_tag", "subject.test_tag"),
        TOOL("tool", "subject.tool"),
        TRANSACTION("transaction", "subject.transaction"),
        VERIFICATION("verification", "subject.verification"),
        WORK_RULE("work_rule", "subject.work_rule"),
        WORK_RULE_DRAFT("work_rule_draft", "subject.work_rule_draft"),
        WORK_RULE_PROPOSAL("work_rule_proposal", "subject.work_rule_proposal"),
        WORK_RULE_REV("work_rule_rev", "subject.work_rule_rev"),
        WORK_RULE_SET("work_rule_set", "subject.work_rule_set"),
        WORK_RULE_SET_ORDER("work_rule_set_order", "subject.work_rule_set_order"),
        WORK_RULE_SET_PROJECT("work_rule_set_project", "subject.work_rule_set_project");

        private static final Map<String, Subject> BY_NAME = Arrays.stream(values())
                .collect(Collectors.toUnmodifiableMap(Subject::serverName, Function.identity()));

        private final String serverName;
        private final String key;

        /** The subject of {@code name}, the name with {@code _} for a space or {@code -}. */
        static Optional<Subject> of(String name) {
            return Optional.ofNullable(BY_NAME.get(name.replace(' ', '_').replace('-', '_')));
        }
    }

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
        return args.stream().map(argument -> phrase(scope, argument)).toArray();
    }

    /** The argument as the phrase it is, with the values in it read the same way; a list of reasons nests them. */
    private static Object phrase(String scope, String argument) {
        return ErrorPhrase.match(scope, argument)
                .<Object>map(phrase -> new DefaultMessageSourceResolvable(new String[] {phrase.messageKey()},
                        phrases(scope, phrase.arguments()), argument))
                .orElse(argument);
    }

    /** The subject that {@code name} is, or the name as it is when no subject has it. */
    private static Object subject(String name) {
        return Subject.of(name).<Object>map(subject -> new DefaultMessageSourceResolvable(new String[] {subject.key()}, name))
                .orElse(name);
    }
}
