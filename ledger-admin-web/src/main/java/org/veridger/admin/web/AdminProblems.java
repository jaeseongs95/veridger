// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.ErrorSubjects;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.springframework.context.MessageSource;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.context.support.DefaultMessageSourceResolvable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.util.IdGenerator;

/**
 * The one place that turns a failure of the admin web into a problem detail (RFC 9457): the business failures of the
 * sealed {@link LedgerException} hierarchy by a complete {@code switch} (status by code, sentence from the message
 * bundles in the language of the request), and the HTTP-only refusal of an identity that is not the owner. A problem
 * carries the {@code code} token of the external contract; a server failure carries a {@code traceId} (also logged)
 * and never the text of the original failure.
 */
@Component
@RequiredArgsConstructor
public class AdminProblems {

    /** The token of a signed-in identity that is not the owner (the owner list of the OIDC sign-in). */
    public static final String FORBIDDEN = "FORBIDDEN";

    private static final Map<String, String> ERROR_KEYS = Map.of(
            "FORBIDDEN", "error.FORBIDDEN",
            "OIDC_CANCELLED", "error.OIDC_CANCELLED",
            "OIDC_EMAIL_UNVERIFIED", "error.OIDC_EMAIL_UNVERIFIED",
            "OIDC_NOT_OWNER", "error.OIDC_NOT_OWNER",
            "OIDC_SIGN_IN_EXPIRED", "error.OIDC_SIGN_IN_EXPIRED",
            "OIDC_FAILED", "error.OIDC_FAILED");

    private static final Map<String, String> FIELD_ERROR_KEYS = Map.ofEntries(
            Map.entry("author.MUST_MATCH", "form.error.author.MUST_MATCH"),
            Map.entry("author.MUST_START_WITH", "form.error.author.MUST_START_WITH"),
            Map.entry("confirm_impact.REQUIRED", "form.error.confirm_impact.REQUIRED"),
            Map.entry("confirm_reactivation.REQUIRED", "form.error.confirm_reactivation.REQUIRED"),
            Map.entry("confirmName.MUST_MATCH", "form.error.confirmName.MUST_MATCH"),
            Map.entry("family_ids.REQUIRED", "form.error.family_ids.REQUIRED"),
            Map.entry("project_code.MUST_MATCH", "form.error.project_code.MUST_MATCH"),
            Map.entry("project_id.MUST_MATCH", "form.error.project_id.MUST_MATCH"),
            Map.entry("redirectUrisText.OAUTH_REDIRECT_URI_INVALID", "form.error.redirectUrisText.OAUTH_REDIRECT_URI_INVALID"),
            Map.entry("tags.NOT_ACTIVE_CODE", "form.error.tags.NOT_ACTIVE_CODE"),
            Map.entry("ttlValue.OUT_OF_RANGE", "form.error.ttlValue.OUT_OF_RANGE"));

    /** The label that an input has on its page, by its wire path: it names the input where the page cannot mark it. */
    private static final Map<String, String> LABEL_KEYS = Map.ofEntries(
            Map.entry("attributes", "projects.attributes"),
            Map.entry("name_ko", "codes.nameKo"),
            Map.entry("name_en", "codes.nameEn"),
            Map.entry("description_ko", "codes.descriptionKo"),
            Map.entry("description_en", "codes.descriptionEn"),
            Map.entry("milestone_name", "milestones.name"),
            Map.entry("milestone_description", "milestones.description"),
            Map.entry("title", "col.title"),
            Map.entry("symptom", "milestones.symptom"),
            Map.entry("root_cause", "milestones.rootCause"),
            Map.entry("summary", "milestones.summary"),
            Map.entry("acceptance_criteria", "milestones.acceptance"),
            Map.entry("purpose", "milestones.purpose"),
            Map.entry("success_condition", "milestones.successCondition"),
            Map.entry("category", "common.category"),
            Map.entry("severity", "common.severity"),
            Map.entry("reason", "history.reason"),
            Map.entry("name", "rules.sets.name"),
            Map.entry("set_code", "rules.sets.code"),
            Map.entry("set_codes", "rules.linkedSets.reorderLabel"),
            Map.entry("body", "rules.field.body"),
            Map.entry("level", "rules.field.level"),
            Map.entry("role", "rules.field.role"),
            Map.entry("kind_code", "rules.field.kind"),
            Map.entry("phases", "rules.field.phases"),
            Map.entry("adr_ref", "rules.field.adrRef"),
            Map.entry("overrides_rule_id", "rules.field.overrides"),
            Map.entry("source_quote", "rules.field.sourceQuote"),
            Map.entry("active", "projects.status"),
            Map.entry("note", "oauth.keys.rotateNote"),
            Map.entry("milestone_ids", "milestones.title"),
            Map.entry("fromMilestoneId", "milestones.tests.source"),
            Map.entry("scope", "grants.scopes"),
            Map.entry("scopes", "grants.scopes"),
            Map.entry("projectScopes", "grants.scopes"),
            Map.entry("project", "common.project"),
            Map.entry("project_id", "common.project"));

    private static final Map<String, String> REASON_ERROR_KEYS = Map.of(
            ValidationReason.REQUIRED.name(), "form.error.REQUIRED",
            ValidationReason.MUST_NOT_BE_BLANK.name(), "form.error.REQUIRED",
            ValidationReason.MUST_MATCH.name(), "form.error.MUST_MATCH",
            ValidationReason.MUST_BE_AT_MOST_CHARS.name(), "form.error.MUST_BE_AT_MOST_CHARS",
            ValidationReason.MUST_BE_CHARS_RANGE.name(), "form.error.MUST_BE_CHARS_RANGE",
            ValidationReason.NOT_AN_INTEGER.name(), "form.error.NOT_AN_INTEGER",
            ValidationReason.OUT_OF_RANGE.name(), "form.error.OUT_OF_RANGE",
            ValidationReason.MUST_BE_POSITIVE.name(), "form.error.MUST_BE_POSITIVE",
            ValidationReason.UNKNOWN_VALUE.name(), "form.error.UNKNOWN_VALUE");

    private static final Set<ConflictCode> OUTDATED = EnumSet.of(ConflictCode.VERSION_CONFLICT,
            ConflictCode.CHANGED_SINCE_READ, ConflictCode.CONCURRENT_MODIFICATION);

    private final MessageSource messages;
    private final IdGenerator ids;

    public ProblemDetail problem(LedgerException failure, Locale locale) {
        HttpStatus status = status(failure);
        ProblemDetail problem = switch (failure) {
            case ValidationException invalid -> validation(invalid, locale);
            case TrustException trust -> plain(trust, trust.args(), locale);
            case TransitionException transition -> plain(transition, transition.args(), locale);
            case ConflictException conflict -> plain(conflict, conflict.args(), locale);
            case LookupException lookup -> plain(lookup, lookup.args(), locale);
            case AdminException admin -> plain(admin, admin.args(), locale);
            case InfrastructureException infrastructure -> plain(infrastructure, infrastructure.args(), locale);
        };
        problem.setStatus(status);
        problem.setProperty("code", failure.code().token());
        if (!failure.details().isEmpty()) {
            problem.setProperty("details", failure.details());
        }
        return problem;
    }

    /** A problem for a status that has no business code: the sentence comes from the bundle key {@code error.<token>}. */
    public ProblemDetail problem(HttpStatus status, String token, Locale locale) {
        String key = ERROR_KEYS.getOrDefault(token, "error." + token);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status,
                messages.getMessage(key, new Object[0], token, locale));
        problem.setProperty("code", token);
        return problem;
    }

    /** The trace id of a server failure: it is in the problem and in the log line of the failure. */
    public String newTraceId() {
        return ids.generateId().toString();
    }

    /** The status of a failure, mapping OAuth PAUSED refusals to 503 Service Unavailable. */
    static HttpStatus status(LedgerException failure) {
        if (failure instanceof ValidationException invalid && !invalid.issues().isEmpty()
                && invalid.issues().getFirst().reason() == ValidationReason.OAUTH_PAUSED) {
            return HttpStatus.SERVICE_UNAVAILABLE;
        }
        return status(failure.code());
    }

    /** The status of a code, by a complete switch over the code enums. */
    static HttpStatus status(ErrorCode code) {
        return switch (code) {
            case TrustCode _ -> HttpStatus.FORBIDDEN;
            case ValidationCode _ -> HttpStatus.BAD_REQUEST;
            case TransitionCode _, ConflictCode _ -> HttpStatus.CONFLICT;
            case LookupCode _ -> HttpStatus.NOT_FOUND;
            case AdminCode admin -> switch (admin) {
                case AGENT_TOKEN_FORBIDDEN, UNAUTHORIZED, PASSKEY_ASSERTION_INVALID -> HttpStatus.UNAUTHORIZED;
                case DNS_REBINDING_BLOCKED, CSRF_REJECTED, PASSKEY_APPROVAL_REQUIRED, PASSKEY_APPROVAL_INVALID,
                    PASSKEY_NONE_REGISTERED, PASSKEY_CODE_INVALID, REAUTH_REQUIRED -> HttpStatus.FORBIDDEN;
                case PASSKEY_HOST_MISMATCH, PASSKEY_HTTPS_REQUIRED -> HttpStatus.BAD_REQUEST;
                case PASSKEY_LAST_KEY, PASSKEY_ALREADY_REGISTERED -> HttpStatus.CONFLICT;
                case TOO_MANY_AUTH_FAILURES -> HttpStatus.TOO_MANY_REQUESTS;
                case COMMON_CODE_DELETE_FORBIDDEN -> HttpStatus.METHOD_NOT_ALLOWED;
                case PAYLOAD_TOO_LARGE -> HttpStatus.CONTENT_TOO_LARGE;
            };
            case InfrastructureCode infrastructure -> switch (infrastructure) {
                case DRIVER_NOT_CONFIGURED -> HttpStatus.SERVICE_UNAVAILABLE;
                case DRIVER_INVALID -> HttpStatus.BAD_REQUEST;
                case INTEGRITY_VIOLATION -> HttpStatus.CONFLICT;
                case INTERNAL_ERROR, SCHEMA_FILE_NAME_INVALID, SCHEMA_VERSION_DUPLICATE, SCHEMA_VERSION_GAP,
                    SCHEMA_FILES_UNREADABLE, SCHEMA_DATABASE_UNREACHABLE, SCHEMA_HISTORY_MISSING,
                    SCHEMA_HISTORY_NOT_CREATED, SCHEMA_APPLIED_FILE_MISSING, SCHEMA_DIGEST_MISMATCH,
                    SCHEMA_RECORDED_FAILED, SCHEMA_OUT_OF_ORDER, SCHEMA_PENDING, SCHEMA_MIGRATION_FAILED,
                    SCHEMA_DATA_CONFLICT, SCHEMA_UPGRADE_PATH, SCHEMA_UPGRADE_UNFINISHED, SCHEMA_ATTRIBUTE_NAME_TAKEN,
                    SCHEMA_ENCODING_NOT_UTF8,
                    SCHEMA_GRANT_FAILED, SCHEMA_TABLE_NOT_GRANTED, SCHEMA_NOT_USABLE,
                    SCHEMA_DATABASE_NOT_OWNED,
                    JVM_ZONE_NOT_UTC, SESSION_ZONE_NOT_UTC,
                    SESSION_CLOCK_UNREADABLE, DATABASE_COLLATION_INSENSITIVE, DATABASE_PRODUCT_UNREADABLE, DATABASE_PRODUCT_UNSUPPORTED,
                    DATABASE_PRODUCT_MISMATCH, DATABASE_VERSION_TOO_OLD, ARTIFACT_CORRUPTED, ARTIFACT_STORAGE_UNSAFE, ARTIFACT_KEY_MISSING,
                    ARTIFACT_STORAGE_IO_ERROR, MANAGEMENT_PORT_SEPARATE, OAUTH_SIGNING_KEY_UNUSABLE,
                    OAUTH_KEY_STORAGE_UNSAFE, OAUTH_KEY_STORAGE_IO_ERROR -> HttpStatus.INTERNAL_SERVER_ERROR;
            };
        };
    }

    private ProblemDetail validation(ValidationException failure, Locale locale) {
        List<ValidationIssue> issues = failure.issues();
        ProblemDetail problem;
        if (failure.code() == ValidationCode.VALIDATION_FAILED && !issues.isEmpty()) {
            ValidationIssue first = issues.getFirst();
            problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                    first.path() + ": " + reason(first, locale));
            problem.setProperty("errors", issues.stream()
                    .map(issue -> new Issue(issue.path(), reason(issue, locale), issue.allowed())).toList());
        } else {
            problem = plain(failure, failure.args(), locale);
        }
        return problem;
    }

    /**
     * The sentences for the inputs of a form that failed validation, by the wire path of the input, in the order of the
     * issues (the first sentence of a path wins). Unlike the problem detail for an API client, a sentence here is made
     * for a person: it names no internal field and no pattern. The bundle key {@code form.error.<path>.<REASON>} has the
     * sentence of one input, {@code form.error.<REASON>} the one of the reason for any input; a reason that has neither
     * falls back to the sentence of the reason bundles.
     */
    public Map<String, String> fieldMessages(ValidationException failure, Locale locale) {
        Map<String, String> sentences = new LinkedHashMap<>();
        for (ValidationIssue issue : failure.issues()) {
            sentences.putIfAbsent(issue.path(), sentence(issue, locale));
        }
        return sentences;
    }

    private String sentence(ValidationIssue issue, Locale locale) {
        String reason = issue.reason().name();
        String fieldKey = FIELD_ERROR_KEYS.getOrDefault(issue.path() + "." + reason,
                "form.error." + issue.path() + "." + reason);
        String reasonKey = REASON_ERROR_KEYS.getOrDefault(reason, "form.error." + reason);
        MessageSourceResolvable resolvable = new DefaultMessageSourceResolvable(
                new String[] {fieldKey, reasonKey, issue.reason().messageKey()},
                ErrorSubjects.reasonArguments(issue.reason(), issue.reasonArgs()), reason);
        return messages.getMessage(resolvable, locale);
    }

    /**
     * What the alert of a form says about the failed inputs that its page does not mark, those whose path is not in
     * {@code marked}: the sentence of the input itself when it has one, else the sentence of the reason behind the label of the
     * input. A value without a label is one that the page sends by itself, so the reader is told to load the page again. The
     * wire path is never shown.
     */
    public String unmarkedMessage(ValidationException failure, Predicate<String> marked, Locale locale) {
        return failure.issues().stream().filter(issue -> !marked.test(issue.path()))
                .map(issue -> named(issue, locale)).distinct().collect(Collectors.joining(" "));
    }

    private String named(ValidationIssue issue, Locale locale) {
        String sentence = sentence(issue, locale);
        if (FIELD_ERROR_KEYS.containsKey(issue.path() + "." + issue.reason().name())) {
            return sentence;
        }
        // the path of a project attribute carries its name: attributes.<name>
        int dot = issue.path().indexOf('.');
        String key = LABEL_KEYS.get(dot < 0 ? issue.path() : issue.path().substring(0, dot));
        if (key == null) {
            return Objects.requireNonNullElse(
                    messages.getMessage("form.error.sentValue", new Object[] {sentence}, sentence, locale), sentence);
        }
        String label = messages.getMessage(key, new Object[0], key, locale)
                + (dot < 0 ? "" : " (" + issue.path().substring(dot + 1) + ")");
        return label + ": " + sentence;
    }

    /**
     * What a page says about a refusal. The sentence of the problem is made for a client: where it names an entity as the store
     * does (a value that is taken, content that changed, an entity that is not there), the page has a sentence of its own.
     */
    public @Nullable String pageDetail(LedgerException failure, ProblemDetail problem, Locale locale) {
        return switch (failure) {
            case ConflictException conflict when conflict.code() == ConflictCode.DUPLICATE_KEY ->
                messages.getMessage("form.taken", new Object[0], problem.getDetail(), locale);
            case ConflictException conflict when isOutdated(conflict) ->
                messages.getMessage("form.outdated", new Object[0], problem.getDetail(), locale);
            case LookupException lookup when lookup.code() == LookupCode.NOT_FOUND && !lookup.args().isEmpty() ->
                messages.getMessage("form.notFound", new Object[] {lookup.args().getLast()}, problem.getDetail(), locale);
            default -> problem.getDetail();
        };
    }

    /** Whether somebody else changed the content of a form after its page was opened, or while it was sent. */
    static boolean isOutdated(LedgerException failure) {
        return failure.code() instanceof ConflictCode code && OUTDATED.contains(code);
    }

    /** The one sentence above a form whose inputs are marked: the details are next to the inputs. */
    public String formSummary(Locale locale) {
        return Objects.requireNonNullElse(
                messages.getMessage("form.error.summary", new Object[0], "form.error.summary", locale), "form.error.summary");
    }

    /** One failed input of a form: where, why, and the allowed values of a closed set. */
    public record Issue(String path, String reason, List<String> allowed) {
    }

    private ProblemDetail plain(LedgerException failure, List<String> args, Locale locale) {
        MessageSourceResolvable resolvable = new DefaultMessageSourceResolvable(
                new String[] {failure.code().messageKey()}, ErrorSubjects.arguments(failure.code(), args),
                failure.code().token());
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, messages.getMessage(resolvable, locale));
    }

    private String reason(ValidationIssue issue, Locale locale) {
        MessageSourceResolvable resolvable = new DefaultMessageSourceResolvable(
                new String[] {issue.reason().messageKey()}, ErrorSubjects.reasonArguments(issue.reason(), issue.reasonArgs()),
                issue.reason().name());
        return messages.getMessage(resolvable, locale);
    }
}
