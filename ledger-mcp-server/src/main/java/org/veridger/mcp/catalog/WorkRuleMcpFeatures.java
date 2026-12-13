// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.catalog;

import io.modelcontextprotocol.server.McpServerFeatures.SyncPromptSpecification;
import io.modelcontextprotocol.server.McpServerFeatures.SyncResourceTemplateSpecification;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.ErrorCodes;
import io.modelcontextprotocol.spec.McpSchema.GetPromptResult;
import io.modelcontextprotocol.spec.McpSchema.Prompt;
import io.modelcontextprotocol.spec.McpSchema.PromptArgument;
import io.modelcontextprotocol.spec.McpSchema.PromptMessage;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceResult;
import io.modelcontextprotocol.spec.McpSchema.ResourceTemplate;
import io.modelcontextprotocol.spec.McpSchema.Role;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.TextResourceContents;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.support.MessageSourceAccessor;
import org.springframework.stereotype.Component;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.workrule.WorkRuleMarkdown;

/**
 * Registers the MCP resource template {@code veridger://projects/{id}/rules} ({@code text/markdown}) and the
 * {@code work_rules} prompt on {@link McpSyncServer}. Both render the exact same deterministic Markdown snapshot
 * returned by {@code ledger_rules(format=markdown)} and {@code ledger-cli rules-export}.
 */
@Component
public class WorkRuleMcpFeatures implements SmartInitializingSingleton {

    public static final String RESOURCE_NAME = "project_work_rules";
    public static final String RESOURCE_URI_TEMPLATE = "veridger://projects/{id}/rules";
    public static final String RESOURCE_URI_PREFIX = "veridger://projects/";
    public static final String RESOURCE_URI_SUFFIX = "/rules";
    public static final String RESOURCE_MIME = "text/markdown";

    public static final String PROMPT_NAME = "work_rules";
    public static final String PROMPT_ARG_PROJECT = "project";

    public static final String RESOURCE_DESC_KEY = "resource." + RESOURCE_NAME;
    public static final String PROMPT_DESC_KEY = "prompt." + PROMPT_NAME;
    public static final String PROMPT_ARG_PROJECT_KEY = "prompt." + PROMPT_NAME + ".arg." + PROMPT_ARG_PROJECT;

    private final McpSyncServer server;
    private final WorkRuleReadService rules;
    private final MessageSourceAccessor messages;
    private final DescriptionVersions versions;

    public WorkRuleMcpFeatures(@Lazy McpSyncServer server, WorkRuleReadService rules,
            MessageSourceAccessor modelMessages, DescriptionVersions versions) {
        this.server = server;
        this.rules = rules;
        this.messages = modelMessages;
        this.versions = versions;
    }

    @Override
    public void afterSingletonsInstantiated() {
        String resourceDesc = versions.stamp(RESOURCE_NAME, text(RESOURCE_DESC_KEY));
        ResourceTemplate template = ResourceTemplate.builder(RESOURCE_URI_TEMPLATE, RESOURCE_NAME)
                .description(resourceDesc)
                .mimeType(RESOURCE_MIME)
                .build();
        server.addResourceTemplate(new SyncResourceTemplateSpecification(template, (exchange, req) -> {
            String uri = req.uri();
            String projectId = extractProjectId(uri);
            String markdown = renderOrMcpError(projectId, uri);
            TextResourceContents content = TextResourceContents.builder(uri, markdown)
                    .mimeType(RESOURCE_MIME)
                    .build();
            return ReadResourceResult.builder(List.of(content)).build();
        }));

        String promptDesc = versions.stamp(PROMPT_NAME, text(PROMPT_DESC_KEY));
        Prompt prompt = Prompt.builder(PROMPT_NAME)
                .description(promptDesc)
                .arguments(List.of(PromptArgument.builder(PROMPT_ARG_PROJECT)
                        .description(text(PROMPT_ARG_PROJECT_KEY))
                        .required(true)
                        .build()))
                .build();
        server.addPrompt(new SyncPromptSpecification(prompt, (exchange, req) -> {
            Map<String, Object> args = req.arguments();
            Object raw = args == null ? null : args.get(PROMPT_ARG_PROJECT);
            String projectId = raw == null ? null : Objects.toString(raw, "");
            if (projectId == null || projectId.isBlank()) {
                throw McpError.builder(ErrorCodes.INVALID_PARAMS)
                        .message("Required prompt argument missing: " + PROMPT_ARG_PROJECT)
                        .build();
            }
            String markdown = renderOrMcpError(projectId, null);
            PromptMessage message = new PromptMessage(Role.USER, TextContent.builder(markdown).build());
            return GetPromptResult.builder(List.of(message)).description(promptDesc).build();
        }));
    }

    private String renderOrMcpError(String projectId, String resourceUri) {
        try {
            return rules.renderMarkdown(projectId, WorkRuleMarkdown.LANG_EN);
        } catch (LookupException e) {
            if (resourceUri != null) {
                throw McpError.RESOURCE_NOT_FOUND.apply(resourceUri);
            }
            throw McpError.builder(ErrorCodes.INVALID_PARAMS).message(e.getMessage()).build();
        } catch (ValidationException e) {
            throw McpError.builder(ErrorCodes.INVALID_PARAMS).message(e.getMessage()).build();
        }
    }

    static String extractProjectId(String uri) {
        if (uri == null || !uri.startsWith(RESOURCE_URI_PREFIX) || !uri.endsWith(RESOURCE_URI_SUFFIX)) {
            throw McpError.builder(ErrorCodes.INVALID_PARAMS)
                    .message("Resource URI must match " + RESOURCE_URI_TEMPLATE)
                    .build();
        }
        String id = uri.substring(RESOURCE_URI_PREFIX.length(), uri.length() - RESOURCE_URI_SUFFIX.length());
        if (id.isBlank() || id.contains("/")) {
            throw McpError.builder(ErrorCodes.INVALID_PARAMS)
                    .message("Resource URI must match " + RESOURCE_URI_TEMPLATE)
                    .build();
        }
        return id;
    }

    private String text(String key) {
        return messages.getMessage(key, key);
    }
}
