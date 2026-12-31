// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpServerFeatures.SyncPromptSpecification;
import io.modelcontextprotocol.server.McpServerFeatures.SyncResourceTemplateSpecification;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.ErrorCodes;
import io.modelcontextprotocol.spec.McpSchema.GetPromptRequest;
import io.modelcontextprotocol.spec.McpSchema.GetPromptResult;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceRequest;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.TextResourceContents;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.support.MessageSourceAccessor;
import org.springframework.context.support.StaticMessageSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.McpCatalogReadService;
import org.veridger.attestation.ProductVersion;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.Deprecations;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.workrule.ExportLanguage;
import org.veridger.mcp.oauth.OAuthCallerAuthentication;

/**
 * Boundary tests for {@link WorkRuleMcpFeatures}: URI extraction, prompt parameter validation,
 * OAuth vs non-OAuth caller binding, and fail-closed MCP error translation.
 */
@VeridgerKind("UNIT")
class WorkRuleMcpFeaturesBoundaryTest {

    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();

    @AfterEach
    void close() {
        context.close();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6658")
    @Test
    @DisplayName("extractProjectId accepts valid project URIs and rejects null, wrong prefix/suffix, blank, and nested slashes")
    void extractProjectIdBoundaries() {
        assertThat(WorkRuleMcpFeatures.extractProjectId("veridger://projects/p1/rules")).isEqualTo("p1");

        for (String bad : Arrays.asList(
                null,
                "https://example.com/projects/p1/rules",
                "veridger://projects/p1/other",
                "veridger://projects/   /rules",
                "veridger://projects/a/b/rules")) {
            assertThatThrownBy(() -> WorkRuleMcpFeatures.extractProjectId(bad))
                    .isInstanceOfSatisfying(McpError.class,
                            e -> assertThat(e.getJsonRpcError().code()).isEqualTo(ErrorCodes.INVALID_PARAMS));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6659")
    @Test
    @DisplayName("Resource and prompt handlers bind OAuth caller, validate prompt args, and translate Trust/Lookup/Validation failures")
    void resourceAndPromptHandlersErrorMappingAndAuthBinding() {
        McpSyncServer server = mock(McpSyncServer.class);
        McpCatalogReadService reads = mock(McpCatalogReadService.class);
        MessageSourceAccessor messages = new MessageSourceAccessor(new StaticMessageSource(), Locale.ROOT);

        // the refresh puts the features together and has them register their resource and prompt, as at a start of the server
        context.registerBean(McpSyncServer.class, () -> server);
        context.registerBean(McpCatalogReadService.class, () -> reads);
        context.registerBean(MessageSourceAccessor.class, () -> messages);
        context.registerBean(String.class, () -> ProductVersion.current().text());
        context.registerBean(Deprecations.class, () -> new Deprecations(List.of()));
        context.register(DescriptionVersions.class, WorkRuleMcpFeatures.class);
        context.refresh();

        ArgumentCaptor<SyncResourceTemplateSpecification> resCap =
                ArgumentCaptor.forClass(SyncResourceTemplateSpecification.class);
        ArgumentCaptor<SyncPromptSpecification> promptCap =
                ArgumentCaptor.forClass(SyncPromptSpecification.class);
        verify(server).addResourceTemplate(resCap.capture());
        verify(server).addPrompt(promptCap.capture());

        var resHandler = resCap.getValue().readHandler();
        var promptHandler = promptCap.getValue().promptHandler();

        // Prompt argument validation: null arguments, missing key, null value, blank value
        assertThatThrownBy(() -> promptHandler.apply(null,
                GetPromptRequest.builder(WorkRuleMcpFeatures.PROMPT_NAME).build()))
                .isInstanceOfSatisfying(McpError.class,
                        e -> assertThat(e.getJsonRpcError().code()).isEqualTo(ErrorCodes.INVALID_PARAMS));
        assertThatThrownBy(() -> promptHandler.apply(null,
                GetPromptRequest.builder(WorkRuleMcpFeatures.PROMPT_NAME).arguments(Map.of()).build()))
                .isInstanceOfSatisfying(McpError.class,
                        e -> assertThat(e.getJsonRpcError().code()).isEqualTo(ErrorCodes.INVALID_PARAMS));
        Map<String, @Nullable Object> nullValMap = new HashMap<>();
        nullValMap.put("project", null);
        assertThatThrownBy(() -> promptHandler.apply(null,
                GetPromptRequest.builder(WorkRuleMcpFeatures.PROMPT_NAME).arguments(nullValMap).build()))
                .isInstanceOfSatisfying(McpError.class,
                        e -> assertThat(e.getJsonRpcError().code()).isEqualTo(ErrorCodes.INVALID_PARAMS));
        assertThatThrownBy(() -> promptHandler.apply(null,
                GetPromptRequest.builder(WorkRuleMcpFeatures.PROMPT_NAME).arguments(Map.of("project", "   ")).build()))
                .isInstanceOfSatisfying(McpError.class,
                        e -> assertThat(e.getJsonRpcError().code()).isEqualTo(ErrorCodes.INVALID_PARAMS));

        // OAuth exchange binds AuthorId into CallerScope for both resource and prompt
        McpSyncServerExchange oauthExchange = mock(McpSyncServerExchange.class);
        McpTransportContext transport = McpTransportContext.create(
                Map.of(OAuthCallerAuthentication.TRANSPORT_AUTHOR_KEY, AuthorId.of("claude:oauth-reader")));
        when(oauthExchange.transportContext()).thenReturn(transport);
        when(reads.renderRulesMarkdown(null, "p1", ExportLanguage.EN.token())).thenReturn("# Work Rules: p1\n");

        ReadResourceResult resOk = resHandler.apply(oauthExchange,
                ReadResourceRequest.builder("veridger://projects/p1/rules").build());
        assertThat(resOk.contents()).singleElement().isInstanceOfSatisfying(TextResourceContents.class,
                c -> assertThat(c.text()).isEqualTo("# Work Rules: p1\n"));

        GetPromptResult promptOk = promptHandler.apply(oauthExchange,
                GetPromptRequest.builder(WorkRuleMcpFeatures.PROMPT_NAME).arguments(Map.of("project", "p1")).build());
        assertThat(promptOk.messages()).singleElement().satisfies(m -> assertThat(((TextContent) m.content()).text())
                .isEqualTo("# Work Rules: p1\n"));

        // Non-OAuth exchange (null transport context, empty transport context, and normal return path) runs without CallerScope
        McpSyncServerExchange nullCtxExchange = mock(McpSyncServerExchange.class);
        when(nullCtxExchange.transportContext()).thenReturn(null);
        McpSyncServerExchange emptyCtxExchange = mock(McpSyncServerExchange.class);
        when(emptyCtxExchange.transportContext()).thenReturn(McpTransportContext.EMPTY);
        when(reads.renderRulesMarkdown(null, "p-direct", ExportLanguage.EN.token())).thenReturn("# Direct\n");
        assertThat(resHandler.apply(null, ReadResourceRequest.builder("veridger://projects/p-direct/rules").build())
                .contents()).singleElement().isInstanceOfSatisfying(TextResourceContents.class,
                        c -> assertThat(c.text()).isEqualTo("# Direct\n"));

        when(reads.renderRulesMarkdown(null, "p-unauth", ExportLanguage.EN.token()))
                .thenThrow(new TrustException(TrustCode.HOST_ATTESTATION_REQUIRED, List.of()));
        assertThatThrownBy(() -> resHandler.apply(null,
                ReadResourceRequest.builder("veridger://projects/p-unauth/rules").build()))
                .isInstanceOfSatisfying(McpError.class,
                        e -> assertThat(e.getJsonRpcError().code()).isEqualTo(ErrorCodes.RESOURCE_NOT_FOUND));
        assertThatThrownBy(() -> promptHandler.apply(nullCtxExchange,
                GetPromptRequest.builder(WorkRuleMcpFeatures.PROMPT_NAME).arguments(Map.of("project", "p-unauth"))
                        .build()))
                .isInstanceOfSatisfying(McpError.class, e -> {
                    assertThat(e.getJsonRpcError().code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
                    assertThat(e.getJsonRpcError().message()).contains("OAuth 2.1");
                });

        // SESSION_NOT_GRANTED on prompt returns non-leaking message
        when(reads.renderRulesMarkdown(null, "p-denied", ExportLanguage.EN.token()))
                .thenThrow(new TrustException(TrustCode.SESSION_NOT_GRANTED, List.of("a", "read", "p-denied")));
        assertThatThrownBy(() -> promptHandler.apply(emptyCtxExchange,
                GetPromptRequest.builder(WorkRuleMcpFeatures.PROMPT_NAME).arguments(Map.of("project", "p-denied"))
                        .build()))
                .isInstanceOfSatisfying(McpError.class, e -> {
                    assertThat(e.getJsonRpcError().code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
                    assertThat(e.getJsonRpcError().message()).contains("Project not accessible or not found");
                });

        // LookupException -> RESOURCE_NOT_FOUND on resource, INVALID_PARAMS on prompt
        when(reads.renderRulesMarkdown(null, "p-missing", ExportLanguage.EN.token()))
                .thenThrow(new LookupException(LookupCode.NOT_FOUND, List.of("project", "p-missing")));
        assertThatThrownBy(() -> resHandler.apply(oauthExchange,
                ReadResourceRequest.builder("veridger://projects/p-missing/rules").build()))
                .isInstanceOfSatisfying(McpError.class,
                        e -> assertThat(e.getJsonRpcError().code()).isEqualTo(ErrorCodes.RESOURCE_NOT_FOUND));
        assertThatThrownBy(() -> promptHandler.apply(oauthExchange,
                GetPromptRequest.builder(WorkRuleMcpFeatures.PROMPT_NAME).arguments(Map.of("project", "p-missing"))
                        .build()))
                .isInstanceOfSatisfying(McpError.class, e -> {
                    assertThat(e.getJsonRpcError().code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
                    assertThat(e.getJsonRpcError().message()).contains("Project not accessible or not found");
                });

        // ValidationException -> INVALID_PARAMS on both resource and prompt
        when(reads.renderRulesMarkdown(eq(null), eq("bad!id"), any()))
                .thenThrow(ValidationException.invalid("project", ValidationReason.MUST_MATCH));
        assertThatThrownBy(() -> resHandler.apply(oauthExchange,
                ReadResourceRequest.builder("veridger://projects/bad!id/rules").build()))
                .isInstanceOfSatisfying(McpError.class,
                        e -> assertThat(e.getJsonRpcError().code()).isEqualTo(ErrorCodes.INVALID_PARAMS));
        assertThatThrownBy(() -> promptHandler.apply(oauthExchange,
                GetPromptRequest.builder(WorkRuleMcpFeatures.PROMPT_NAME).arguments(Map.of("project", "bad!id"))
                        .build()))
                .isInstanceOfSatisfying(McpError.class,
                        e -> assertThat(e.getJsonRpcError().code()).isEqualTo(ErrorCodes.INVALID_PARAMS));
    }
}
