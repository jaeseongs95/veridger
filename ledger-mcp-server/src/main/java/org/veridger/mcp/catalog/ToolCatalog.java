// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.catalog;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.annotation.spring.SyncMcpAnnotationProviders;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.support.MessageSourceAccessor;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.attestation.ArgumentsDigest;
import org.veridger.domain.context.CallerScope;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.ToolContract;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.workrule.WorkRuleFormat;
import org.veridger.mcp.error.ToolResults;
import org.veridger.mcp.oauth.OAuthCallerAuthentication;
import org.veridger.mcp.reflection.CodeSlot;
import org.veridger.mcp.reflection.ToolBinding;
import org.veridger.mcp.reflection.ToolBindings;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WorkRuleNoticeEnricher;
import tools.jackson.databind.json.JsonMapper;

/**
 * The tools of the server as the model sees them. Once the context is up, the catalog takes the tool definitions
 * that Spring AI makes from the {@code @McpTool} methods of the adapters and registers each one on the server, built for
 * this server: every object of its input schema closed (an unknown argument is refused), the descriptions resolved from the
 * message bundle with the version marker of the server in front ({@link DescriptionVersions}), the closed sets of the
 * domain as enumerations, and the places that hold a common code filled with the active codes of the group. The handler of a
 * registered tool binds the arguments and calls the adapter method
 * through {@link ToolBinding}, so the errors become the tool result in one place.
 *
 * <p>The catalog is the only one that registers a tool: the annotation scanner of Spring AI is off
 * ({@code spring.ai.mcp.server.annotation-scanner.enabled=false} in {@code application.yml}), so the server starts with no tool
 * and nothing is registered twice (the SDK logs a WARN, {@code Replace existing Tool}, for a tool that it replaces, and the
 * level of that logger is left as it is so that a real problem still shows). The same call that the scanner makes,
 * {@link SyncMcpAnnotationProviders#toolSpecifications}, gives the definitions here.
 *
 * <p>The codes live in the database and other processes change them. {@link #refreshIfChanged()} reads the
 * {@code code_revision}; when it moved, only the tools whose definition really changed are registered again, which
 * announces {@code list_changed} to the open sessions. A tool is replaced in one step, never removed first, so a
 * client that lists the tools meanwhile gets the old or the new definition and never a partial list.
 *
 * <p>The server is injected lazily: a bean that asks for it while the context is still being built would see the server
 * without any tool.
 */
@Component
public class ToolCatalog implements SmartInitializingSingleton {

    private static final Logger LOG = LoggerFactory.getLogger(ToolCatalog.class);

    private static final Set<String> READ_ONLY_TOOLS = Stream.concat(
            ToolContract.READ.stream(),
            Stream.of("ledger_whoami", "ledger_rule_drafts", "artifact_status", "artifact_read",
                    "artifact_download_chunk"))
            .collect(Collectors.toUnmodifiableSet());

    private final McpSyncServer server;
    private final List<ToolAdapter> adapters;
    private final ToolBindings bindings;
    private final CommonCodeService codes;
    private final ToolResults results;
    private final MessageSourceAccessor messages;
    private final DescriptionVersions versions;
    private final JsonMapper mapper;
    private final WorkRuleNoticeEnricher noticeEnricher;

    /** The tool definitions as Spring AI makes them from the annotations, and how to call each tool, by tool name. */
    private final Map<String, Tool> base = new LinkedHashMap<>();
    private final Map<String, ToolBinding> bound = new LinkedHashMap<>();

    /** The input schema of every tool the catalog registered, which is switched when the codes change. */
    private final Map<String, LiveSchema> liveSchemas = new LinkedHashMap<>();
    private long registeredRevision = -1;

    public ToolCatalog(@Lazy McpSyncServer server, List<ToolAdapter> adapters, ToolBindings bindings,
            CommonCodeService codes, ToolResults results, MessageSourceAccessor modelMessages,
            DescriptionVersions versions, JsonMapper mapper, WorkRuleNoticeEnricher noticeEnricher) {
        this.server = server;
        this.adapters = adapters;
        this.bindings = bindings;
        this.codes = codes;
        this.results = results;
        this.messages = modelMessages;
        this.versions = versions;
        this.mapper = mapper;
        this.noticeEnricher = noticeEnricher;
    }

    @Override
    public void afterSingletonsInstantiated() {
        synchronized (this) {
            adapters.stream()
                    .sorted(Comparator.comparing(ToolAdapter::toolName, Comparator.nullsFirst(Comparator.naturalOrder())))
                    .forEach(this::take);
            registerAll();
        }
    }

    /** The single tool definition that the adapter's {@code @McpTool} gives, verified against {@link ToolAdapter#toolName()}. */
    private void take(ToolAdapter adapter) {
        String adapterType = AopUtils.getTargetClass(adapter).getName();
        String expectedName = Objects.requireNonNull(adapter.toolName(),
                "toolName of " + adapterType);
        List<SyncToolSpecification> specs = SyncMcpAnnotationProviders.toolSpecifications(List.of(adapter));
        if (specs.size() != 1) {
            throw new IllegalStateException("tool adapter " + adapterType
                    + " must declare exactly one @McpTool method, found " + specs.size());
        }
        Tool specTool = specs.getFirst().tool();
        if (!Objects.equals(expectedName, specTool.name())) {
            throw new IllegalStateException("tool adapter " + adapterType
                    + " declares toolName()=" + expectedName + " but @McpTool name=" + specTool.name());
        }
        if (base.containsKey(expectedName)) {
            throw new IllegalStateException("duplicate MCP tool adapter for " + expectedName);
        }
        List<ToolBinding> adapterBindings = bindings.bind(adapter);
        if (adapterBindings.size() != 1 || !Objects.equals(expectedName, adapterBindings.getFirst().name())) {
            throw new IllegalStateException("tool adapter " + adapterType
                    + " bound unexpected tool name for " + expectedName);
        }
        base.put(expectedName, specTool);
        bound.put(expectedName, adapterBindings.getFirst());
    }

    /** Registers the tools again when the common codes changed since the last registration. */
    public synchronized void refreshIfChanged() {
        long current = codes.revision();
        if (current != registeredRevision) {
            LOG.info("the common codes changed (revision {}), the tools are registered again", current);
            registerAll();
        }
    }

    private void registerAll() {
        long readRevision = codes.revision();
        Map<String, Tool> registered = new LinkedHashMap<>();
        server.listTools().forEach(tool -> registered.put(tool.name(), tool));
        List<SyncToolSpecification> added = new ArrayList<>();
        boolean switched = false;
        for (Map.Entry<String, ToolBinding> entry : bound.entrySet()) {
            String name = entry.getKey();
            Tool wanted = definition(base.get(name), entry.getValue());
            LiveSchema live = liveSchemas.get(name);
            if (live == null) {
                live = new LiveSchema(wanted.inputSchema());
                liveSchemas.put(name, live);
                added.add(specification(wanted, live, entry.getValue()));
            } else if (!Objects.equals(wanted, registered.get(name))) {
                if (!Objects.equals(wanted.description(), registered.get(name).description())) {
                    // the SDK keeps the description in the definition it holds, which cannot be switched in place: a tool whose
                    // description changed (the version marker included) is replaced, and the SDK announces it itself
                    added.add(specification(wanted, live, entry.getValue()));
                }
                live.switchTo(wanted.inputSchema());
                switched = true;
            }
        }
        // a tool that is new to the server, or whose description changed, is added (the server announces list_changed itself);
        // a tool whose schema moved is switched in place, which the server does not see, so it is announced here, once
        added.forEach(server::addTool);
        if (switched && added.isEmpty()) {
            server.notifyToolsListChanged();
        }
        registeredRevision = readRevision;
    }

    /** The tool with the live schema as its input schema, and the handler that binds the arguments and runs it. */
    private SyncToolSpecification specification(Tool definition, LiveSchema schema, ToolBinding binding) {
        Tool.Builder registered = Tool.builder(definition.name(), schema).title(definition.title())
                .description(definition.description()).annotations(definition.annotations())
                .meta(definition.meta());
        if (definition.outputSchema() != null) {
            registered.outputSchema(definition.outputSchema());
        }
        Map<String, Object> originalOutput = base.get(definition.name()).outputSchema();
        SchemaDocument output = SchemaDocument.copyOf(originalOutput == null ? Map.of() : originalOutput);
        return SyncToolSpecification.builder().tool(registered.build())
                .callHandler((exchange, request) -> {
                    McpTransportContext transportContext = exchange == null ? null : exchange.transportContext();
                    Object boundAuthor = transportContext == null ? null
                            : transportContext.get(OAuthCallerAuthentication.TRANSPORT_AUTHOR_KEY);
                    if (boundAuthor instanceof AuthorId oauthAuthor) {
                        if (binding.declaresParameter(ArgumentsDigest.ATTESTATION_MEMBER)
                                && hasHostAttestation(request.arguments())) {
                            return results.run(() -> {
                                throw new TrustException(TrustCode.ATTESTATION_BINDING_MISMATCH, List.of("session"),
                                        Map.of("field", List.of("session")));
                            });
                        }
                        return CallerScope.supplyAs(oauthAuthor, () -> invokeTool(request, output, binding));
                    }
                    return invokeTool(request, output, binding);
                }).build();
    }

    private static boolean hasHostAttestation(@Nullable Map<String, Object> arguments) {
        if (arguments == null) {
            return false;
        }
        Object presented = arguments.get(ArgumentsDigest.ATTESTATION_MEMBER);
        return presented instanceof String text && !text.isBlank();
    }

    private CallToolResult invokeTool(CallToolRequest request, SchemaDocument output, ToolBinding binding) {
        return results.run(() -> {
            Map<String, Object> args = request.arguments();
            if ("ledger_rules".equals(binding.name()) && args != null
                    && Objects.equals(WorkRuleFormat.MARKDOWN.token(), args.get("format"))
                    && args.get(ResultOptions.FIELD_SELECTION_ARGUMENT) != null) {
                throw ValidationException.invalid("format", ValidationReason.WORK_RULES_MARKDOWN_CONFLICT);
            }
            ResultOptions options = ResultOptions.parse(args, output);
            Object value = binding.call(args, Set.of(ResultOptions.FIELD_SELECTION_ARGUMENT,
                    ResultOptions.STRUCTURED_ONLY));
            Object enriched = noticeEnricher.enrich(value, args);
            return new ToolResults.Success(options.fields().project(enriched, mapper), options.structuredOnly());
        });
    }

    private Tool definition(Tool original, ToolBinding binding) {
        SchemaDocument input = SchemaDocument.copyOf(original.inputSchema());
        input.addResponseOptions(text("param.result_fields"), text("param.structured_only"));
        input.closeObjects();
        binding.choiceSlots().forEach(slot -> input.restrict(slot.path(), slot.values()));
        input.rewriteDescriptions(this::text);
        binding.codeSlots().forEach(slot -> fillCodes(input, slot));
        versions.markParameters(original.name(), input);
        ToolAnnotations annotations = defaultAnnotations(original);
        Tool.Builder definition = Tool.builder(original.name(), input.toSdk()).title(original.title())
                .description(versions.stamp(original.name(), text(original.description()))).annotations(annotations)
                .meta(original.meta());
        if (original.outputSchema() != null) {
            SchemaDocument output = SchemaDocument.copyOf(original.outputSchema());
            output.rewriteDescriptions(this::text);
            output.allowNullProperties();
            output.allowFieldSelection();
            output.wrapAsApiResult();
            definition.outputSchema(output.toSdk());
        }
        return definition.build();
    }

    private static ToolAnnotations defaultAnnotations(Tool original) {
        boolean readOnly = READ_ONLY_TOOLS.contains(original.name());
        return new ToolAnnotations(original.title(), readOnly, Boolean.FALSE, Boolean.TRUE, Boolean.FALSE,
                Boolean.FALSE);
    }

    /** The enumeration and the description of a code place: the fixed values and the active codes of the group. */
    private void fillCodes(SchemaDocument input, CodeSlot slot) {
        List<CommonCode> active = codes.list(slot.group()).stream().filter(CommonCode::active)
                .sorted(Comparator.comparingInt(CommonCode::sortOrder).thenComparing(code -> code.code().value()))
                .toList();
        input.restrict(slot.path(), Stream.concat(slot.fixed().stream(), active.stream()
                .map(code -> code.code().value())).distinct().toList());
        String listing = active.isEmpty() ? empty(slot.group())
                : String.join("\n", active.stream().map(this::line).toList());
        String described = input.description(slot.path()).orElse("");
        input.describe(slot.path(), described.isBlank() ? listing : described + "\n" + listing);
    }

    /**
     * Compact schema summary: {@code CODE (name_en)} ({@link CommonCode} guarantees non-blank {@code nameEn} with
     * fallback to {@code nameKo}); a relation kind appends its direction note. Full bilingual descriptions live in
     * {@code ledger_codes}.
     */
    private String line(CommonCode code) {
        return code.code().value() + " (" + code.nameEn() + ")" + directionNote(code);
    }

    /** What the line of a relation kind ends with: the order of its two ends matters (the first is the subject), or not. */
    private String directionNote(CommonCode code) {
        if (code.group() != CodeGroup.RELATION_KIND) {
            return "";
        }
        return " " + messages.getMessage(code.direction() == CodeDirection.GIVEN ? "catalog.directed"
                : "catalog.undirected");
    }

    private String empty(CodeGroup group) {
        return messages.getMessage("catalog.empty", new Object[] {group.name()}, group.name());
    }

    /** A description in a tool declaration is a message key; a text that is no key stays as it is. */
    private String text(String keyOrText) {
        return messages.getMessage(keyOrText, keyOrText);
    }
}
