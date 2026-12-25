// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.api;

import java.lang.reflect.RecordComponent;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.method.HandlerMethod;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;

/**
 * Names the failed fields of a request to the administration API as the request names them. The ledger refuses a value under its
 * own name for it ({@code name_ko}, {@code project_id}), which a caller of the API never wrote. The one place that turns a
 * refusal into an answer asks here, so a controller needs nothing of its own but a {@link LedgerField} where the two names differ
 * by more than their spelling.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class RequestFields {

    private static final Pattern WORD_START = Pattern.compile("_([a-z0-9])");

    /** The refusal with the names of the request; the same one when {@code handler} is not of the administration API. */
    public static ValidationException named(ValidationException refusal, @Nullable Object handler) {
        if (!(handler instanceof HandlerMethod method)
                || !Objects.equals(RequestFields.class.getPackageName(), method.getBeanType().getPackageName())) {
            return refusal;
        }
        List<ValidationIssue> issues = refusal.issues().stream().map(issue -> named(issue, method)).toList();
        return new ValidationException((ValidationCode) refusal.code(), refusal.args(), issues, refusal.details(), refusal);
    }

    private static ValidationIssue named(ValidationIssue issue, HandlerMethod method) {
        if (issue.reason() == ValidationReason.UNKNOWN_ARGUMENT) {
            // the caller made the name up: it is repeated as it was written
            return issue;
        }
        // only the first name is a field of the ledger; what follows is an index or the name of a value (attributes.test_cases)
        String path = issue.path();
        int end = 0;
        while (end < path.length() && path.charAt(end) != '.' && path.charAt(end) != '[') {
            end++;
        }
        String field = path.substring(0, end);
        for (MethodParameter parameter : method.getMethodParameters()) {
            String found = parameter.hasParameterAnnotation(RequestBody.class)
                    ? find(parameter.getParameterType(), field) : null;
            if (found != null) {
                return at(issue, found + path.substring(end));
            }
        }
        return at(issue, camelCase(field) + path.substring(end));
    }

    /** Where the body has the field, inside a nested object as {@code attributes.atrb01}; null when it has none of that name. */
    private static @Nullable String find(Class<?> body, String field) {
        if (!body.isRecord()) {
            return null;
        }
        for (RecordComponent component : body.getRecordComponents()) {
            LedgerField named = component.getAnnotation(LedgerField.class);
            if (Objects.equals(named == null ? component.getName() : named.value(), named == null ? camelCase(field) : field)) {
                return component.getName();
            }
        }
        for (RecordComponent component : body.getRecordComponents()) {
            String nested = find(component.getType(), field);
            if (nested != null) {
                return component.getName() + "." + nested;
            }
        }
        return null;
    }

    private static ValidationIssue at(ValidationIssue issue, String path) {
        return new ValidationIssue(path, issue.reason(), issue.reasonArgs(), issue.allowed());
    }

    private static String camelCase(String name) {
        return WORD_START.matcher(name).replaceAll(match -> match.group(1).toUpperCase(Locale.ROOT));
    }
}
