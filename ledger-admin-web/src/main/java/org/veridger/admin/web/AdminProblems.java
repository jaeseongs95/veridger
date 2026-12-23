// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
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

    private static final Map<String, String> FIELD_ERROR_KEYS = Map.of(
            "author.MUST_MATCH", "form.error.author.MUST_MATCH",
            "author.MUST_START_WITH", "form.error.author.MUST_START_WITH",
            "confirm_impact.REQUIRED", "form.error.confirm_impact.REQUIRED",
            "confirmName.MUST_MATCH", "form.error.confirmName.MUST_MATCH",
            "project_code.MUST_MATCH", "form.error.project_code.MUST_MATCH",
            "project_id.MUST_MATCH", "form.error.project_id.MUST_MATCH",
            "redirectUrisText.OAUTH_REDIRECT_URI_INVALID", "form.error.redirectUrisText.OAUTH_REDIRECT_URI_INVALID",
            "tags.NOT_ACTIVE_CODE", "form.error.tags.NOT_ACTIVE_CODE",
            "ttlValue.OUT_OF_RANGE", "form.error.ttlValue.OUT_OF_RANGE");

    private static final Map<String, String> REASON_ERROR_KEYS = Map.of(
            "REQUIRED", "form.error.REQUIRED",
            "MUST_NOT_BE_BLANK", "form.error.REQUIRED",
            "MUST_MATCH", "form.error.MUST_MATCH",
            "MUST_BE_AT_MOST_CHARS", "form.error.MUST_BE_AT_MOST_CHARS",
            "MUST_BE_CHARS_RANGE", "form.error.MUST_BE_CHARS_RANGE",
            "NOT_AN_INTEGER", "form.error.NOT_AN_INTEGER",
            "OUT_OF_RANGE", "form.error.OUT_OF_RANGE",
            "UNKNOWN_VALUE", "form.error.UNKNOWN_VALUE");

    private final MessageSource messages;
    private final IdGenerator ids;

    public AdminProblems(MessageSource messages, IdGenerator ids) {
        this.messages = messages;
        this.ids = ids;
    }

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
                    SCHEMA_DATA_CONFLICT, SCHEMA_UPGRADE_PATH, SCHEMA_UPGRADE_UNFINISHED, SCHEMA_ENCODING_NOT_UTF8,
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
            String reason = issue.reason().name();
            String fieldKey = FIELD_ERROR_KEYS.getOrDefault(issue.path() + "." + reason,
                    "form.error." + issue.path() + "." + reason);
            String reasonKey = REASON_ERROR_KEYS.getOrDefault(reason, "form.error." + reason);
            MessageSourceResolvable resolvable = new DefaultMessageSourceResolvable(
                    new String[] {fieldKey, reasonKey, issue.reason().messageKey()},
                    issue.reasonArgs().toArray(), reason);
            sentences.putIfAbsent(issue.path(), messages.getMessage(resolvable, locale));
        }
        return sentences;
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
                new String[] {failure.code().messageKey()}, args.toArray(), failure.code().token());
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, messages.getMessage(resolvable, locale));
    }

    private String reason(ValidationIssue issue, Locale locale) {
        MessageSourceResolvable resolvable = new DefaultMessageSourceResolvable(
                new String[] {issue.reason().messageKey()}, issue.reasonArgs().toArray(), issue.reason().name());
        return messages.getMessage(resolvable, locale);
    }
}
