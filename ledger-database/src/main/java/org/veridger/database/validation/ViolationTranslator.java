// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.validation;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ElementKind;
import jakarta.validation.Path;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.io.Serial;
import java.lang.annotation.Annotation;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.StreamSupport;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.validation.Between;
import org.veridger.domain.validation.Consistent;
import org.veridger.domain.validation.HasVisibleText;
import org.veridger.domain.validation.SelfConsistent;
import org.veridger.domain.value.VisibleText;
import tools.jackson.databind.PropertyNamingStrategies;

/**
 * Turns the violations of Jakarta Validation into the domain's {@link ValidationException} (code VALIDATION_FAILED, the
 * wire name of the property as the path). It is the one place that does; the method validation of the services and
 * the batch both use it.
 *
 * <p>It is a plain class and not a bean on purpose: the method validation advice that uses it is created inside a
 * {@code BeanPostProcessor}, which Spring instantiates before any ordinary bean exists, so the processor makes this
 * class with {@code new} and no container can inject it there.
 */
public final class ViolationTranslator {

    /** The constraint attributes that the arguments of a reason are made of, in the order of its placeholders. */
    private static final Map<ValidationReason, List<String>> REASON_ATTRIBUTES = Map.of(
            ValidationReason.MUST_BE_AT_MOST_CHARS, List.of("max"),
            ValidationReason.MUST_HOLD_ITEMS, List.of("min", "max"),
            ValidationReason.MUST_BE_CHARS_RANGE, List.of("min", "max"),
            ValidationReason.OUT_OF_RANGE, List.of("min", "max"),
            ValidationReason.MUST_MATCH, List.of("regexp"));

    /** The reasons of the standard constraints that are written without a message. */
    private static final Map<Class<? extends Annotation>, ValidationReason> STANDARD_REASONS = Map.of(
            NotBlank.class, ValidationReason.REQUIRED,
            NotEmpty.class, ValidationReason.REQUIRED,
            Positive.class, ValidationReason.MUST_BE_POSITIVE,
            PositiveOrZero.class, ValidationReason.MUST_NOT_BE_NEGATIVE,
            Pattern.class, ValidationReason.MUST_MATCH);

    /** The snake case of the wire names is Jackson's own: the same rule that writes and reads the JSON of the ledger. */
    private static final class WireNames extends PropertyNamingStrategies.SnakeCaseStrategy {

        @Serial
        private static final long serialVersionUID = 1L;

        String of(String property) {
            return translate(property);
        }
    }

    private static final WireNames WIRE = new WireNames();

    private final String pathPrefix;

    /**
     * The wire name of a property ({@code maxRows} is {@code max_rows}), for a failure that does not come from a
     * constraint (a form field that cannot be read as its type) and still has to name its path the way the others do.
     */
    public static String wireName(String property) {
        return WIRE.of(property);
    }

    /** Translates to paths as the properties are named. */
    public ViolationTranslator() {
        this("");
    }

    /**
     * Translates to paths below {@code pathPrefix}, for a value that is one element of a request (the operation
     * {@code ops[2]} of a batch has the paths {@code ops[2].reason}).
     */
    public ViolationTranslator(String pathPrefix) {
        this.pathPrefix = pathPrefix;
    }

    /** As {@link #translate(Set, Throwable)} for violations that no exception carried (a value that was validated by hand). */
    public ValidationException translate(Set<? extends ConstraintViolation<?>> violations) {
        return translate(violations, null);
    }

    /**
     * One issue per violated property, in the order of their paths; the first one names the failure. The reason is
     * the one the message template of the constraint names ({@code {reason.REQUIRED}}), its arguments are attributes
     * of the constraint ({@code max} of a size); the interpolated message of the violation is never read, so the
     * result does not depend on the locale of the JVM and the sentence is the business of the reason bundles.
     */
    public ValidationException translate(Set<? extends ConstraintViolation<?>> violations, @Nullable Throwable cause) {
        List<ValidationIssue> issues = violations.stream()
                .flatMap(violation -> issues(violation).stream())
                .distinct()
                .sorted(Comparator.comparing(ValidationIssue::path).thenComparing(ValidationIssue::reason))
                .toList();
        ValidationIssue first = issues.getFirst();
        return new ValidationException(ValidationCode.VALIDATION_FAILED, List.of(first.path()), issues, Map.of(),
                cause);
    }

    /** The issues of a violation: those that a {@link SelfConsistent} record names, or the one of a constraint of a single value. */
    private List<ValidationIssue> issues(ConstraintViolation<?> violation) {
        if (violation.getConstraintDescriptor().getAnnotation() instanceof Consistent
                && violation.getLeafBean() instanceof SelfConsistent bean) {
            return bean.inconsistencies().stream().map(issue -> pathPrefix.isEmpty() ? issue
                    : new ValidationIssue(pathPrefix + '.' + issue.path(), issue.reason(), issue.reasonArgs(), issue.allowed()))
                    .toList();
        }
        ValidationReason reason = reason(violation);
        return List.of(new ValidationIssue(path(violation), reason, reasonArgs(reason, violation)));
    }

    private static ValidationReason reason(ConstraintViolation<?> violation) {
        ValidationReason standard = STANDARD_REASONS.get(violation.getConstraintDescriptor().getAnnotation().annotationType());
        boolean ownMessage = violation.getMessageTemplate().startsWith("{reason.");
        return standard == null || ownMessage ? ValidationReason.ofTemplate(violation.getMessageTemplate()) : standard;
    }

    /**
     * The arguments of a reason: the constraint attributes its pattern names, in the order of its placeholders, or the character
     * that a {@link HasVisibleText} refuses.
     */
    private static List<String> reasonArgs(ValidationReason reason, ConstraintViolation<?> violation) {
        if (reason == ValidationReason.CONTAINS_CONTROL_CHAR && violation.getInvalidValue() instanceof String text
                && violation.getConstraintDescriptor().getAnnotation() instanceof HasVisibleText rule) {
            return List.of(VisibleText.codePointName(VisibleText.firstDisallowed(text, rule.multiLine())));
        }
        Map<String, Object> attributes = violation.getConstraintDescriptor().getAttributes();
        return REASON_ATTRIBUTES.getOrDefault(reason, List.of()).stream()
                .map(name -> String.valueOf(attributes.get(name))).toList();
    }

    /**
     * The path that the constraint names, or the wire name of the property path: the property nodes only, in snake case
     * ({@code maxRows} is max_rows). The constraint of a parameter that is a single value has no property, so its path is the name
     * of the parameter.
     */
    private String path(ConstraintViolation<?> violation) {
        if (violation.getConstraintDescriptor().getAnnotation() instanceof Between range && !range.path().isEmpty()) {
            return range.path();
        }
        List<Path.Node> nodes = StreamSupport.stream(violation.getPropertyPath().spliterator(), false).toList();
        ElementKind named = nodes.stream().anyMatch(node -> node.getKind() == ElementKind.PROPERTY) ? ElementKind.PROPERTY
                : ElementKind.PARAMETER;
        StringBuilder wire = new StringBuilder(pathPrefix);
        for (Path.Node node : nodes) {
            if (node.getKind() == named && node.getName() != null) {
                if (!wire.isEmpty()) {
                    wire.append('.');
                }
                wire.append(WIRE.of(node.getName()));
            }
        }
        return wire.toString();
    }
}
