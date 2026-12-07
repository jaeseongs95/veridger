// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.catalog;

import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;
import org.springframework.stereotype.Component;

/**
 * The version marker that stands in front of every tool description, as the model reads it: {@code [Veridger 14.2.0]}.
 *
 * <p>The marker is the version of the server, which is the version of the build, so it moves with every release by itself
 * and no tool declares a version of its own. It tells a client that holds a description with another version that it holds a
 * stale definition and has to connect again; it does not say that anybody read the description again. The review of the
 * descriptions is held by the SHA-256 fingerprint of each tool ({@code <tool>.descriptionSha256} in the English message
 * bundle): it changes only when the class of that tool or the input and output contract it reaches changes, and a test fails
 * for that tool alone until its descriptions were read again against the new contract. The schema that a client is served is
 * also shaped centrally for every tool (closed objects, the enumerations of the choices and codes, the response options, the
 * result envelope); that processing has one fingerprint of its own ({@value #SCHEMA_PROCESSING_SHA256_KEY}), which fails for
 * all tools at once until their descriptions were read again against the schema they are served.
 */
@Component
public class DescriptionVersions {

    /** The name that stands in front of the version. */
    public static final String PRODUCT = "Veridger";

    /** The end of the bundle key that pins the SHA-256 fingerprint of a tool's class and I/O contract. */
    public static final String SHA256_KEY_SUFFIX = ".descriptionSha256";

    /** The bundle key that pins the SHA-256 fingerprint of the central processing of the served schema of every tool. */
    public static final String SCHEMA_PROCESSING_SHA256_KEY = "catalog.schemaProcessing" + SHA256_KEY_SUFFIX;

    private final String serverVersion;

    public DescriptionVersions(McpServerProperties server) {
        this.serverVersion = server.getVersion();
    }

    /** The version of the server (the version of the build). */
    public String serverVersion() {
        return serverVersion;
    }

    /** The marker that stands in front of the description of the tool: the product and the version of the server. */
    public String marker(String tool) {
        return "[" + PRODUCT + " " + serverVersion + "] ";
    }

    /** The description of the tool with the marker in front. */
    public String stamp(String tool, String description) {
        return marker(tool) + description;
    }
}
