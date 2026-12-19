// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.catalog;

import java.util.Objects;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.support.MessageSourceAccessor;
import org.springframework.stereotype.Component;
import org.veridger.domain.rule.Deprecation;
import org.veridger.domain.rule.Deprecations;

/**
 * The version marker that stands in front of every tool description, as the model reads it: {@code [Veridger 15.0.0]}.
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
 *
 * <p>A deprecated tool or top-level argument ({@link Deprecations}, docs/compatibility.md) gets the deprecation notice of the
 * bundle ({@code deprecated.notice}: since when, the major version that removes it, what replaces it) in front of its
 * description, right after the version marker, so a model reads it before anything else of the description.
 */
@Component
public class DescriptionVersions {

    /** The name that stands in front of the version. */
    public static final String PRODUCT = "Veridger";

    /** The end of the bundle key that pins the SHA-256 fingerprint of a tool's class and I/O contract. */
    public static final String SHA256_KEY_SUFFIX = ".descriptionSha256";

    /** The bundle key of the notice in front of a deprecated tool or argument: {0} since, {1} removed in, {2} replacement. */
    static final String NOTICE_KEY = "deprecated.notice";

    /** The bundle key that pins the SHA-256 fingerprint of the central processing of the served schema of every tool. */
    public static final String SCHEMA_PROCESSING_SHA256_KEY = "catalog.schemaProcessing" + SHA256_KEY_SUFFIX;

    private final String serverVersion;
    private final Deprecations deprecations;
    private final MessageSourceAccessor messages;

    @Autowired
    public DescriptionVersions(McpServerProperties server, MessageSourceAccessor modelMessages) {
        this(Objects.requireNonNull(server, "server").getVersion(), Deprecations.PRODUCT, modelMessages);
    }

    /** The seam of the tests that name deprecations of their own; the product names those of {@link Deprecations#PRODUCT}. */
    DescriptionVersions(String serverVersion, Deprecations deprecations, MessageSourceAccessor messages) {
        this.serverVersion = Objects.requireNonNull(serverVersion, "serverVersion");
        this.deprecations = Objects.requireNonNull(deprecations, "deprecations");
        this.messages = Objects.requireNonNull(messages, "messages");
    }

    /** The version of the server (the version of the build). */
    public String serverVersion() {
        return serverVersion;
    }

    /** The marker that stands in front of the description of the tool: the product and the version of the server. */
    public String marker(String tool) {
        return "[" + PRODUCT + " " + serverVersion + "] ";
    }

    /** The description of the tool with the marker in front, and the deprecation notice of a deprecated tool after it. */
    public String stamp(String tool, String description) {
        return marker(tool) + deprecations.tool(tool).map(this::notice).orElse("") + description;
    }

    /** Puts the deprecation notice in front of the description of every deprecated top-level argument of the tool. */
    void markParameters(String tool, SchemaDocument input) {
        String prefix = tool + ".";
        for (Deprecation deprecation : deprecations.of(Deprecation.Kind.PARAMETER)) {
            if (deprecation.name().startsWith(prefix)) {
                String argument = deprecation.name().substring(prefix.length());
                input.describe(argument, notice(deprecation) + input.description(argument).orElse(""));
            }
        }
    }

    private String notice(Deprecation deprecation) {
        return messages.getMessage(NOTICE_KEY, new Object[] {deprecation.since(),
                Integer.toString(deprecation.removedIn()), deprecation.replacement()});
    }
}
