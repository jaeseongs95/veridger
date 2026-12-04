// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.catalog;

import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;
import org.springframework.context.support.MessageSourceAccessor;
import org.springframework.stereotype.Component;

/**
 * The version of the description of each tool, as the model reads it in front of the description: {@code [Veridger 14.0.0]}.
 *
 * <p>Each tool declares the version of its own description in the English message bundle ({@code <tool>.descriptionVersion},
 * one place; the Korean bundle has no such key). A release moves every declaration by hand after the description of the tool
 * was read again, and a test fails for a tool whose declared version is not the version of the build, so a description that
 * nobody looked at is found before it ships. The server states its own version in its instructions; a client that holds a
 * description with another version holds a stale definition and has to connect again.
 */
@Component
public class DescriptionVersions {

    /** The name that stands in front of the version. */
    public static final String PRODUCT = "Veridger";

    /** The end of the bundle key that declares the version of the description of a tool. */
    public static final String KEY_SUFFIX = ".descriptionVersion";

    /** The end of the bundle key that pins the SHA-256 fingerprint of a tool's class and I/O contract. */
    public static final String SHA256_KEY_SUFFIX = ".descriptionSha256";

    /** What the marker shows for a tool that declares no version (a test fails for it; the server still starts). */
    static final String UNDECLARED = "undeclared";

    private final String serverVersion;
    private final MessageSourceAccessor messages;

    public DescriptionVersions(McpServerProperties server, MessageSourceAccessor modelMessages) {
        this.serverVersion = server.getVersion();
        this.messages = modelMessages;
    }

    /** The version of the server (the version of the build). */
    public String serverVersion() {
        return serverVersion;
    }

    /** The version that the tool declares for its description, or {@code undeclared}. */
    public String declared(String tool) {
        return messages.getMessage(tool + KEY_SUFFIX, UNDECLARED);
    }

    /** The marker that stands in front of the description: the product and the declared version. */
    public String marker(String tool) {
        return "[" + PRODUCT + " " + declared(tool) + "] ";
    }

    /** The description of the tool with the marker in front. */
    public String stamp(String tool, String description) {
        return marker(tool) + description;
    }
}
