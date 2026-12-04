// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PropertyResourceBundle;
import java.util.ResourceBundle;
import org.veridger.mcp.catalog.DescriptionVersions;

/**
 * Single-tool review inspector invoked via {@code ./gradlew :ledger-mcp-server:inspectToolDescription -Ptool=<name>}.
 *
 * <p>Prints the tool's current English and Korean descriptions side by side with its live reflected I/O contract and
 * SHA-256 fingerprint for exactly one tool at a time, so updating a changed tool's fingerprint always happens in the
 * context of reviewing its descriptions.
 */
public final class ToolDescriptionInspector {

    private ToolDescriptionInspector() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 1 || args[0] == null || args[0].isBlank()) {
            throw new IllegalArgumentException(
                    "Provide exactly one MCP tool name (e.g. ./gradlew :ledger-mcp-server:inspectToolDescription -Ptool=ledger_stats)");
        }
        System.out.println(formatReviewReport(args[0].strip(), ToolDescriptionFingerprints.MAIN_JAVA));
    }

    static String formatReviewReport(String toolName, Path sourceRoot) throws IOException {
        Map<String, Class<?>> tools = ToolDescriptionFingerprints.productionTools();
        Class<?> adapterClass = tools.get(toolName);
        if (adapterClass == null) {
            throw new IllegalArgumentException("Unknown MCP tool: " + toolName + " (known: " + tools.keySet() + ")");
        }
        ResourceBundle en = bundle("/messages/mcp.properties");
        ResourceBundle ko = bundle("/messages/mcp_ko.properties");
        List<String> keys = ToolDescriptionFingerprints.messageKeys(adapterClass);
        String shaKey = toolName + DescriptionVersions.SHA256_KEY_SUFFIX;
        String recorded = en.containsKey(shaKey) ? en.getString(shaKey) : "<missing>";
        String current = ToolDescriptionFingerprints.compute(adapterClass, sourceRoot);
        String status = Objects.equals(recorded, current) ? "MATCH" : "CHANGED";

        StringBuilder out = new StringBuilder();
        out.append("=== MCP Tool Description Review: ").append(toolName).append(" ===\n");
        out.append("Class : ").append(adapterClass.getName()).append('\n');
        out.append("Source: ").append(ToolDescriptionFingerprints.sourceFile(adapterClass, sourceRoot)).append('\n');
        out.append('\n');
        out.append("[English Descriptions (messages/mcp.properties)]\n");
        for (String key : keys) {
            out.append("  ").append(key).append(" = ").append(en.containsKey(key) ? en.getString(key) : "<missing>")
                    .append('\n');
        }
        out.append('\n');
        out.append("[Korean Descriptions (messages/mcp_ko.properties)]\n");
        for (String key : keys) {
            out.append("  ").append(key).append(" = ").append(ko.containsKey(key) ? ko.getString(key) : "<missing>")
                    .append('\n');
        }
        out.append('\n');
        out.append("[Live Input/Output Contract]\n");
        out.append(ToolDescriptionFingerprints.canonicalContract(adapterClass));
        out.append('\n');
        out.append("[Fingerprint]\n");
        out.append("  key     : ").append(shaKey).append('\n');
        out.append("  recorded: ").append(recorded).append('\n');
        out.append("  current : ").append(current).append('\n');
        out.append("  status  : ").append(status).append('\n');
        return out.toString();
    }

    private static ResourceBundle bundle(String path) throws IOException {
        try (InputStream stream = Objects.requireNonNull(ToolDescriptionInspector.class.getResourceAsStream(path),
                "Missing classpath resource: " + path)) {
            return new PropertyResourceBundle(stream);
        }
    }
}
