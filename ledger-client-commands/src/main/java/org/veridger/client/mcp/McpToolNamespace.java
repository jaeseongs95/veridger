// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.mcp;

import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.FailureException;

/** Resolves canonical Veridger tool names against a direct server or a portal-added tool namespace. */
public record McpToolNamespace(String prefix, List<String> listed) {

    /** Finds one complete namespace and refuses missing or ambiguous contracts. */
    public static McpToolNamespace require(List<String> listed, List<String> required, String shown) {
        Set<String> available = Set.copyOf(listed);
        Set<String> candidates = new LinkedHashSet<>();
        candidates.add("");
        for (String exposed : listed) {
            for (String canonical : required) {
                if (Objects.equals(exposed, canonical)) {
                    candidates.add("");
                } else if (exposed.endsWith("_" + canonical)) {
                    candidates.add(exposed.substring(0, exposed.length() - canonical.length()));
                }
            }
        }
        List<String> complete = candidates.stream()
                .filter(candidate -> matches(available, required, candidate) == required.size()).sorted().toList();
        if (complete.contains("")) {
            return new McpToolNamespace("", List.copyOf(listed));
        }
        if (complete.size() == 1) {
            return new McpToolNamespace(complete.getFirst(), List.copyOf(listed));
        }
        if (complete.size() > 1) {
            throw new FailureException(ClientErrorCode.MCP_TOOL_AMBIGUOUS, shown,
                    complete.stream().map(McpToolNamespace::display).reduce((left, right) -> left + ", " + right)
                            .orElse(""));
        }
        String closest = candidates.stream()
                .max(Comparator.comparingInt(candidate -> matches(available, required, candidate)))
                .orElse("");
        List<String> missing = required.stream().filter(name -> !available.contains(closest + name)).toList();
        if (!missing.isEmpty()) {
            throw new FailureException(ClientErrorCode.MCP_TOOL_MISSING, shown, String.join(", ", missing));
        }
        throw new FailureException(ClientErrorCode.MCP_TOOL_MISSING, shown, String.join(", ", required));
    }

    private static int matches(Set<String> available, List<String> required, String prefix) {
        int count = 0;
        for (String name : required) {
            if (available.contains(prefix + name)) {
                count++;
            }
        }
        return count;
    }

    /** Returns the exposed name for one canonical name in this namespace. */
    public String tool(String canonical) {
        return prefix + canonical;
    }

    private static String display(String prefix) {
        return prefix.isEmpty() ? "<direct>" : prefix;
    }
}
