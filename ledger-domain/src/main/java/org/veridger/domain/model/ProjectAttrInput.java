// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.TextRule;

/**
 * The values that the owner sets for one project attribute: the whole attribute is replaced. {@code values} are the codes of a
 * code attribute (blank entries ignored) or the one value of any other attribute; an empty list clears the attribute. {@code main}
 * is the main code of an attribute that has one; without it the first code is main.
 */
public record ProjectAttrInput(String attr, List<String> values, @Nullable String main) {

    public ProjectAttrInput(String attr, @Nullable List<@Nullable String> values, @Nullable String main) {
        this.attr = Objects.requireNonNull(attr, "attr");
        List<String> kept = new ArrayList<>();
        if (values != null) {
            for (String value : values) {
                if (value != null && !value.isBlank()) {
                    kept.add(value.strip());
                }
            }
        }
        this.values = List.copyOf(kept);
        this.main = main == null || main.isBlank() ? null : main.strip();
    }

    /** An input of one value, or of none when {@code value} is blank. */
    public static ProjectAttrInput single(String attr, @Nullable String value) {
        return new ProjectAttrInput(attr, value == null ? List.of() : List.of(value), null);
    }

    /**
     * The rows to store for this input under {@code def}: checked against the type, the code catalog of a code attribute, the
     * number of values and the main value.
     *
     * @param catalog the codes of the group of a code attribute, {@code null} for another type
     * @param current the rows the project holds now (a retired code that it holds may stay)
     * @throws ValidationException VALIDATION_FAILED on the attribute name when a value does not fit
     */
    public List<ProjectAttrValue> rows(ProjectAttrDef def, @Nullable CodeCatalog catalog,
            List<ProjectAttrValue> current) {
        String field = "attributes." + def.name();
        if (values.isEmpty()) {
            if (def.required()) {
                throw ValidationException.invalid(field, ValidationReason.REQUIRED);
            }
            if (main != null) {
                throw ValidationException.invalid(field + ".main", ValidationReason.REQUIRED_WHEN_SET, field);
            }
            return List.of();
        }
        if (def.type() != AttributeFormat.CODE) {
            if (values.size() > 1) {
                throw ValidationException.invalid(field, ValidationReason.MUST_HOLD_ITEMS, "0", "1");
            }
            if (main != null) {
                throw ValidationException.invalid(field + ".main", ValidationReason.EXISTS_ONLY_FOR, "multi_use");
            }
            String text = def.type() == AttributeFormat.TEXT ? textOf(field, values.getFirst())
                    : Objects.requireNonNull(def.type().normalize(field, values.getFirst()));
            return List.of(ProjectAttrValue.ofText(def.name(), text));
        }
        Set<String> codes = new LinkedHashSet<>();
        for (String value : values) {
            if (!codes.add(value)) {
                throw ValidationException.invalid(field, ValidationReason.LISTED_TWICE, value);
            }
        }
        if (codes.size() > def.maxCount()) {
            throw ValidationException.invalid(field, ValidationReason.MUST_HOLD_ITEMS, "0",
                    String.valueOf(def.maxCount()));
        }
        if (main != null && (!def.marksMainCode() || !codes.contains(main))) {
            throw ValidationException.invalid(field + ".main", def.marksMainCode() ? ValidationReason.MUST_MATCH
                    : ValidationReason.EXISTS_ONLY_FOR, def.marksMainCode() ? field : "main_use");
        }
        String mainCode = def.marksMainCode() ? (main != null ? main : codes.iterator().next()) : null;
        List<ProjectAttrValue> rows = new ArrayList<>();
        for (String value : codes) {
            CodeValue code = CodeValue.of(value);
            boolean held = current.stream().anyMatch(row -> Objects.equals(row.code(), code));
            Objects.requireNonNull(catalog, "catalog").check(field, code, held ? code : null);
            rows.add(ProjectAttrValue.ofCode(def.name(), Objects.requireNonNull(def.codeGroup()), code,
                    Objects.equals(value, mainCode)));
        }
        return List.copyOf(rows);
    }

    private static String textOf(String field, String value) {
        try {
            return TextRule.ATTRIBUTE_TEXT.required(value);
        } catch (ValidationException tooLong) {
            throw ValidationException.invalid(field, ValidationReason.MUST_BE_AT_MOST_CHARS, tooLong,
                    String.valueOf(TextRule.ATTRIBUTE_TEXT.max()));
        }
    }
}
