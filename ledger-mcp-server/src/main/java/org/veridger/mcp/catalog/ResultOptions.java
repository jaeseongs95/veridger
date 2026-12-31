// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.catalog;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Response options shared by the tools. They do not become business arguments or enter a write receipt. */
record ResultOptions(Fields fields, boolean structuredOnly) {

    static final String FIELD_SELECTION_ARGUMENT = "fields";
    static final String STRUCTURED_ONLY = "structured_only";
    static final int MAX_PATH_LENGTH = 120;
    /** Names joined by dots. */
    private static final Pattern FIELD_PATH = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*+(?:\\.[A-Za-z_][A-Za-z0-9_]*+)*+");
    private static final TypeReference<Map<String, Object>> DATA_OBJECT = new TypeReference<>() {};

    static ResultOptions parse(@Nullable Map<String, Object> arguments, SchemaDocument output) {
        if (arguments == null) {
            return new ResultOptions(new Fields(), false);
        }
        Object mode = arguments.get(STRUCTURED_ONLY);
        if (mode != null && !(mode instanceof Boolean)) {
            throw ValidationException.invalid(STRUCTURED_ONLY, ValidationReason.WRONG_TYPE,
                    ErrorPhrase.TYPE_PRIMITIVE_BOOLEAN.text());
        }
        Fields fields = new Fields();
        ResultOptions options = new ResultOptions(fields, Boolean.TRUE.equals(mode));
        Object requested = arguments.get(FIELD_SELECTION_ARGUMENT);
        if (requested == null) {
            return options;
        }
        if (!(requested instanceof List<?> paths)) {
            throw ValidationException.invalid(FIELD_SELECTION_ARGUMENT, ValidationReason.WRONG_TYPE,
                    ErrorPhrase.TYPE_ARRAY.text());
        }
        if (paths.isEmpty()) {
            throw ValidationException.invalid(FIELD_SELECTION_ARGUMENT, ValidationReason.REQUIRED);
        }
        for (Object rawPath : paths) {
            if (!(rawPath instanceof String path)) {
                throw ValidationException.invalid(FIELD_SELECTION_ARGUMENT, ValidationReason.WRONG_TYPE,
                        ErrorPhrase.TYPE_JSON_STRING.text());
            }
            if (path.length() > MAX_PATH_LENGTH || !FIELD_PATH.matcher(path).matches()
                    || !output.supportsField(path)) {
                // the search for the known part works on what is repeated: its cost grows with the square of the length
                String repeated = path.substring(0, Math.min(path.length(), MAX_PATH_LENGTH));
                throw ValidationException.invalid(FIELD_SELECTION_ARGUMENT, ValidationReason.UNKNOWN_VALUE,
                        output.fieldsBelow(knownPart(repeated, output)), repeated);
            }
            fields.add(path.split("\\."), 0);
        }
        return options;
    }

    /** The longest beginning of a refused path that the answer can have: what it has below is what the caller may have meant. */
    private static String knownPart(String path, SchemaDocument output) {
        String known = path;
        do {
            known = known.substring(0, Math.max(known.lastIndexOf('.'), 0));
        } while (!known.isEmpty() && !output.supportsField(known));
        return known;
    }

    static final class Fields {
        private final Map<String, Fields> children = new LinkedHashMap<>();
        private boolean entire;

        private void add(String[] path, int index) {
            if (index == path.length) {
                entire = true;
                children.clear();
            } else if (!entire) {
                children.computeIfAbsent(path[index], ignored -> new Fields()).add(path, index + 1);
            }
        }

        Object project(Object output, JsonMapper mapper) {
            if (children.isEmpty()) {
                return output;
            }
            Map<String, Object> source = mapper.convertValue(output, DATA_OBJECT);
            Map<String, @Nullable Object> selected = takeProperties(source);
            // what says that the answer is not the whole: more rows, the period of a page of history rows, the IDs not found,
            // and what a reviewer has to read before a verdict
            keep(source, selected, "truncated", "next_cursor", "at_from", "at_to", "not_found", "review_notice");
            if (source.containsKey("totalBytes") && (children.containsKey("text") || children.containsKey("data"))) {
                keep(source, selected, "offsetBytes", "size", "totalBytes");
            }
            if (source.containsKey("transferUrl") && (source.containsKey("downloadTicket")
                    || (source.containsKey("attachmentId") && source.containsKey("files")))) {
                keep(source, selected, "transferUrl");
            }
            return selected;
        }

        private static void keep(Map<?, ?> source, Map<String, @Nullable Object> target, String... keys) {
            for (String key : keys) {
                if (source.containsKey(key)) {
                    target.putIfAbsent(key, source.get(key));
                }
            }
        }

        private @Nullable Object take(@Nullable Object source) {
            if (entire || source == null) {
                return source;
            }
            if (source instanceof List<?> rows) {
                return rows.stream().map(this::take).toList();
            }
            return source instanceof Map<?, ?> properties ? takeProperties(properties) : Map.of();
        }

        private Map<String, @Nullable Object> takeProperties(Map<?, ?> properties) {
            Map<String, @Nullable Object> selected = new LinkedHashMap<>();
            for (Map.Entry<String, Fields> field : children.entrySet()) {
                String key = field.getKey();
                if (properties.containsKey(key)) {
                    selected.put(key, field.getValue().take(properties.get(key)));
                }
            }
            if (children.containsKey("chain")) {
                // a chain that was cut looks like a whole one without the mark beside it
                keep(properties, selected, "chain_truncated");
            }
            return selected;
        }
    }
}
