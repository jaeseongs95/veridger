// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.reflection;

import java.util.List;

/**
 * An argument of a tool that holds a value of a closed set: the parameter, the schema path of the value
 * ({@link SlotPath}: an array item ends in {@code []}, a variant of a union is named after it) and the allowed
 * values. A value that the tool reads itself is not checked before the tool runs, and the schema names the values as examples.
 */
public record ChoiceSlot(String parameter, String path, List<String> values, boolean readByTheTool) {

    public ChoiceSlot {
        values = List.copyOf(values);
    }
}
