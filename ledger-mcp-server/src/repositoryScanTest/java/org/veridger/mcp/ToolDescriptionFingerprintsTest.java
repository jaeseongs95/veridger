// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonRawValue;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.PropertyResourceBundle;
import java.util.ResourceBundle;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.json.PatchText;
import org.veridger.domain.value.Patch;
import org.veridger.mcp.support.ToolNames;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.SaveFields;
import org.veridger.mcp.tool.ToolAdapter;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.annotation.JsonSerialize;
import tools.jackson.databind.ser.std.ToStringSerializer;

/**
 * Per-tool SHA-256 change detection for MCP tool descriptions.
 *
 * <p>Each production MCP tool lives in its own {@link ToolAdapter} class and pins its expected SHA-256 fingerprint under
 * its name in {@code tool-description-fingerprints.properties}, apart from the message bundles. Modifying either the tool
 * class source or any input or output contract type reachable from that tool changes only the affected tool's SHA-256,
 * forcing a focused review of its English and Korean descriptions without triggering noise on unchanged tools.
 */
@VeridgerKind("UNIT")
class ToolDescriptionFingerprintsTest {

    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-f]{64}");

    private static ResourceBundle bundle(String path) throws IOException {
        try (InputStream stream = ToolDescriptionFingerprintsTest.class.getResourceAsStream(path)) {
            return new PropertyResourceBundle(Objects.requireNonNull(stream, path));
        }
    }

    static List<String> tools() {
        return ToolNames.all();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6553")
    @ParameterizedTest(name = "{0}")
    @MethodSource("tools")
    @DisplayName("every MCP tool class and I/O contract matches its recorded SHA-256")
    void everyToolMatchesItsRecordedSha256(String tool) throws IOException {
        Properties recordedAll = ToolDescriptionFingerprints.recorded();
        Map<String, Class<?>> toolClasses = ToolDescriptionFingerprints.productionTools();

        assertThat(toolClasses).as("dedicated ToolAdapter class for %s", tool).containsKey(tool);
        String recorded = recordedAll.getProperty(tool);
        assertThat(recorded).as("%s must have its SHA-256 fingerprint recorded", tool).isNotNull();
        assertThat(recorded).as("format of %s", tool).matches(SHA256_HEX);

        Class<?> adapterClass = toolClasses.get(tool);
        String actual = ToolDescriptionFingerprints.compute(adapterClass, ToolDescriptionFingerprints.MAIN_JAVA);
        assertThat(Objects.equals(recorded, actual))
                .as("%s", ToolDescriptionFingerprints.mismatchMessage(tool, adapterClass))
                .isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6554")
    @Test
    @DisplayName("the recorded SHA-256 fingerprints match the registered tools 1:1, in the order of their names, and no message bundle holds one")
    void declarationsMatchRegisteredToolsOneToOne() throws IOException {
        List<String> lines;
        try (InputStream stream = ToolDescriptionFingerprintsTest.class.getResourceAsStream(
                ToolDescriptionFingerprints.RECORDED)) {
            lines = Arrays.asList(StandardCharsets.UTF_8.decode(java.nio.ByteBuffer.wrap(
                    Objects.requireNonNull(stream, ToolDescriptionFingerprints.RECORDED).readAllBytes()))
                    .toString().split("\\R"));
        }
        List<String> declared = lines.stream().filter(line -> !line.isBlank() && !line.startsWith("#"))
                .map(line -> line.substring(0, line.indexOf('=')))
                .filter(key -> !key.equals(ToolDescriptionFingerprints.SCHEMA_PROCESSING_KEY))
                .toList();

        assertThat(declared).containsExactlyElementsOf(new TreeSet<>(ToolNames.all()));
        assertThat(new ArrayList<>(ToolDescriptionFingerprints.productionTools().keySet()))
                .containsExactlyElementsOf(new TreeSet<>(ToolNames.all()));
        for (String path : List.of("/messages/mcp.properties", "/messages/mcp_ko.properties")) {
            assertThat(bundle(path).keySet()).as("keys of %s", path)
                    .noneMatch(key -> key.endsWith(".descriptionSha256"))
                    .noneMatch(ToolNames.all()::contains);
        }
    }

    // ------------------------------------------------------------------ mutation & boundary proofs

    enum FixtureChoiceA {
        ALPHA, BETA
    }

    enum FixtureChoiceB {
        ALPHA, BETA, GAMMA
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    record OutputBefore(@JsonProperty("open_issues") int openIssues) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    record OutputAfter(@JsonProperty("open_issues") int openIssues, @JsonProperty("total_issues") int totalIssues) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    record WireAnnotatedBefore(@JsonProperty("payload") @JsonRawValue String payload,
            @Schema(implementation = String.class) @JsonProperty("patch") String patch,
            @JsonProperty("secret") String secret) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    record WireAnnotatedAfter(@JsonProperty("payload") String payload,
            @JsonProperty("patch") String patch,
            @JsonIgnore @JsonProperty("secret") String secret) {
    }

    static final class ToolBeforeDtoChange implements ToolAdapter {
        @Override
        public String toolName() {
            return "fixture_stats";
        }

        @McpTool(name = "fixture_stats", description = "tool.fixture_stats", generateOutputSchema = true)
        public ReadOutputs.Items<OutputBefore> call(
                @McpToolParam(description = "param.mode", required = false) @Choice(from = FixtureChoiceA.class) String mode) {
            return new ReadOutputs.Items<>(List.of(new OutputBefore(FixtureChoiceA.valueOf(mode).ordinal())), false, null);
        }
    }

    static final class ToolSameContractDifferentClass implements ToolAdapter {
        @Override
        public String toolName() {
            return "fixture_stats";
        }

        @McpTool(name = "fixture_stats", description = "tool.fixture_stats", generateOutputSchema = true)
        public ReadOutputs.Items<OutputBefore> call(
                @McpToolParam(description = "param.mode", required = false) @Choice(from = FixtureChoiceA.class) String mode) {
            return new ReadOutputs.Items<>(List.of(new OutputBefore(FixtureChoiceA.valueOf(mode).ordinal())), false, null);
        }
    }

    static final class ToolAfterDtoChange implements ToolAdapter {
        @Override
        public String toolName() {
            return "fixture_stats";
        }

        @McpTool(name = "fixture_stats", description = "tool.fixture_stats", generateOutputSchema = true)
        public ReadOutputs.Items<OutputAfter> call(
                @McpToolParam(description = "param.mode", required = false) @Choice(from = FixtureChoiceA.class) String mode) {
            int openIssues = FixtureChoiceA.valueOf(mode).ordinal();
            return new ReadOutputs.Items<>(List.of(new OutputAfter(openIssues, openIssues + 1)), false, null);
        }
    }

    static final class ToolAfterChoiceChange implements ToolAdapter {
        @Override
        public String toolName() {
            return "fixture_stats";
        }

        @McpTool(name = "fixture_stats", description = "tool.fixture_stats", generateOutputSchema = true)
        public ReadOutputs.Items<OutputBefore> call(
                @McpToolParam(description = "param.mode", required = false) @Choice(from = FixtureChoiceB.class) String mode) {
            return new ReadOutputs.Items<>(List.of(new OutputBefore(FixtureChoiceB.valueOf(mode).ordinal())), false, null);
        }
    }

    static final class ToolWithWireAnnotationsBefore implements ToolAdapter {
        @Override
        public String toolName() {
            return "fixture_wire";
        }

        @McpTool(name = "fixture_wire", description = "tool.fixture_wire", generateOutputSchema = true)
        public List<? extends WireAnnotatedBefore> call() {
            return List.of(new WireAnnotatedBefore("{}", "patch", "secret"));
        }
    }

    static final class ToolWithWireAnnotationsAfter implements ToolAdapter {
        @Override
        public String toolName() {
            return "fixture_wire";
        }

        @McpTool(name = "fixture_wire", description = "tool.fixture_wire", generateOutputSchema = true)
        public List<? extends WireAnnotatedAfter> call() {
            return List.of(new WireAnnotatedAfter("{}", "patch", "secret"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6555")
    @Test
    @DisplayName("editing a tool class source changes only that tool's SHA-256; LF, CRLF, and CR produce the same SHA-256")
    void sourceChangeAndLineEndingNormalization() throws IOException {
        Map<String, Class<?>> tools = ToolDescriptionFingerprints.productionTools();
        Class<?> statsClass = tools.get("ledger_stats");
        Class<?> codesClass = tools.get("ledger_codes");
        String rawSource = Files.readString(
                ToolDescriptionFingerprints.sourceFile(statsClass, ToolDescriptionFingerprints.MAIN_JAVA),
                StandardCharsets.UTF_8);
        String lfSource = rawSource.replace("\r\n", "\n").replace("\r", "\n");

        String baselineStats = ToolDescriptionFingerprints.compute(statsClass, lfSource);
        String crlfStats = ToolDescriptionFingerprints.compute(statsClass, lfSource.replace("\n", "\r\n"));
        String crStats = ToolDescriptionFingerprints.compute(statsClass, lfSource.replace("\n", "\r"));
        String editedStats = ToolDescriptionFingerprints.compute(statsClass, lfSource + "\n// changed\n");
        String baselineCodes = ToolDescriptionFingerprints.compute(codesClass, ToolDescriptionFingerprints.MAIN_JAVA);

        assertThat(crlfStats).isEqualTo(baselineStats);
        assertThat(crStats).isEqualTo(baselineStats);
        assertThat(editedStats).isNotEqualTo(baselineStats);
        assertThat(baselineCodes).isNotEqualTo(baselineStats);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6556")
    @Test
    @DisplayName("contract-level mutations (DTO fields, @Choice values, @JsonRawValue, @Schema, @JsonIgnore, wildcards, sealed permits) change the canonical I/O contract independently of adapter class name")
    void outputDtoAndChoiceMutationsChangeContractIndependentlyOfClassName() {
        String beforeContract = ToolDescriptionFingerprints.canonicalIoContract(ToolBeforeDtoChange.class);
        String sameContract = ToolDescriptionFingerprints.canonicalIoContract(ToolSameContractDifferentClass.class);
        String afterDtoContract = ToolDescriptionFingerprints.canonicalIoContract(ToolAfterDtoChange.class);
        String afterChoiceContract = ToolDescriptionFingerprints.canonicalIoContract(ToolAfterChoiceChange.class);

        // Two distinct classes with identical I/O contract produce byte-for-byte identical canonicalIoContract,
        // proving the differences below are NOT caused by the adapter class name.
        assertThat(sameContract).isEqualTo(beforeContract);
        assertThat(afterDtoContract).isNotEqualTo(beforeContract).contains("json=total_issues");
        assertThat(afterChoiceContract).isNotEqualTo(beforeContract).contains("GAMMA");

        String wireBefore = ToolDescriptionFingerprints.canonicalIoContract(ToolWithWireAnnotationsBefore.class);
        String wireAfter = ToolDescriptionFingerprints.canonicalIoContract(ToolWithWireAnnotationsAfter.class);
        assertThat(wireBefore).contains("rawValue=true", "schemaImpl=java.lang.String").doesNotContain("ignored=true");
        assertThat(wireAfter).contains("ignored=true").doesNotContain("rawValue=true", "schemaImpl=java.lang.String");

        // Verify real production contracts capture @JsonRawValue (ledger_history), @Schema (ledger_batch), and sealed permits (ledger_batch)
        Map<String, Class<?>> tools = ToolDescriptionFingerprints.productionTools();
        assertThat(ToolDescriptionFingerprints.canonicalContract(tools.get("ledger_history"))).contains("rawValue=true");
        assertThat(ToolDescriptionFingerprints.canonicalContract(tools.get("ledger_batch")))
                .contains("schemaImpl=java.lang.String", "PERMITTED:org.veridger.mcp.tool.WriteOutputs$MilestoneChanged");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6557")
    @Test
    @DisplayName("mismatch diagnostics guide review of EN/KO keys and never spoon-feed the new SHA-256; single-tool inspector prints descriptions beside live contract")
    void mismatchDiagnosticAndSingleToolInspector() throws IOException {
        Class<?> statsClass = ToolDescriptionFingerprints.productionTools().get("ledger_stats");
        String actual = ToolDescriptionFingerprints.compute(statsClass, ToolDescriptionFingerprints.MAIN_JAVA);
        String diagnostic = ToolDescriptionFingerprints.mismatchMessage("ledger_stats", statsClass);

        assertThat(diagnostic).contains("ledger_stats", statsClass.getName(), "tool.ledger_stats", "param.project",
                "param.milestone", "inspectToolDescription -Ptool=ledger_stats", "tool-description-fingerprints.properties")
                .doesNotContain(actual);

        String report = ToolDescriptionInspector.formatReviewReport("ledger_stats");
        assertThat(report).contains("MCP Tool Description Review: ledger_stats",
                "[English Descriptions (messages/mcp.properties)]",
                "[Korean Descriptions (messages/mcp_ko.properties)]",
                "[Live Input/Output Contract]",
                "json=total_issues", "json=total_specs", "json=total_tasks",
                "current : " + actual,
                "status  : MATCH");
        ByteArrayOutputStream written = new ByteArrayOutputStream();
        ToolDescriptionInspector.inspect(new String[] {" ledger_stats "},
                new PrintStream(written, true, StandardCharsets.UTF_8));
        assertThat(written.toString(StandardCharsets.UTF_8)).isEqualTo(report + System.lineSeparator());

        assertThatThrownBy(() -> ToolDescriptionInspector.formatReviewReport("no_such_tool"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unknown MCP tool: no_such_tool");
        assertThatThrownBy(() -> ToolDescriptionInspector.main(new String[0]))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ToolDescriptionInspector.main(new String[] {"ledger_stats", "ledger_codes"}))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ------------------------------------------------------------------ (de)serialization annotations

    record PatchedBefore(@JsonProperty("title") @JsonDeserialize(using = PatchText.class) Patch<String> title) {
    }

    record PatchedAfter(@JsonProperty("title") Patch<String> title) {
    }

    record PlainTwin(@JsonProperty("title") Patch<String> title) {
    }

    record FormatBefore(@JsonProperty("at") Instant at) {
    }

    record FormatAfter(@JsonProperty("at") @JsonFormat(shape = JsonFormat.Shape.NUMBER) Instant at) {
    }

    record AccessBefore(@JsonProperty("id") String id) {
    }

    record AccessAfter(@JsonProperty(value = "id", access = JsonProperty.Access.READ_ONLY) String id) {
    }

    record SerializedBefore(@JsonProperty("n") long n) {
    }

    record SerializedAfter(@JsonProperty("n") @JsonSerialize(using = ToStringSerializer.class) long n) {
    }

    record IncludeBefore(@JsonProperty("tags") @JsonInclude(JsonInclude.Include.NON_NULL) List<String> tags) {
    }

    record IncludeAfter(@JsonProperty("tags") @JsonInclude(value = JsonInclude.Include.NON_NULL,
            content = JsonInclude.Include.NON_EMPTY) List<String> tags) {
    }

    record ClassLevelBefore(@JsonProperty("a") String a) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ClassLevelAfter(@JsonProperty("a") String a) {
    }

    enum ConstantBefore {
        ALPHA, BETA
    }

    enum ConstantAfter {
        @JsonProperty("alpha") ALPHA, BETA
    }

    record CreatorBefore(@JsonProperty("a") String a) {
    }

    record CreatorAfter(@JsonProperty("a") String a) {
        @JsonCreator
        static CreatorAfter of(@JsonProperty("a") String a) {
            return new CreatorAfter(a);
        }
    }

    record DefaultMembers(@JsonProperty("id") String id) {
    }

    /** The canonical form of the type graph under {@code root}, with the name of the root written as {@code ROOT}. */
    private static String typesOf(Class<?> root) {
        return ToolDescriptionFingerprints.canonicalTypes(root).replace(root.getName(), "ROOT");
    }

    static Stream<Arguments> serializationMutations() {
        return Stream.of(
                Arguments.of("@JsonDeserialize(using) removed", PatchedBefore.class, PatchedAfter.class),
                Arguments.of("@JsonFormat(shape) added", FormatBefore.class, FormatAfter.class),
                Arguments.of("@JsonProperty(access) set", AccessBefore.class, AccessAfter.class),
                Arguments.of("@JsonSerialize(using) added", SerializedBefore.class, SerializedAfter.class),
                Arguments.of("@JsonInclude(content) set", IncludeBefore.class, IncludeAfter.class),
                Arguments.of("class-level @JsonIgnoreProperties added", ClassLevelBefore.class, ClassLevelAfter.class),
                Arguments.of("enum constant renamed with @JsonProperty", ConstantBefore.class, ConstantAfter.class),
                Arguments.of("@JsonCreator factory added", CreatorBefore.class, CreatorAfter.class));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6558")
    @ParameterizedTest(name = "{0}")
    @MethodSource("serializationMutations")
    @DisplayName("an annotation that changes the JSON (de)serialization of a reachable type changes the canonical contract")
    void serializationAnnotationsChangeTheContract(String mutation, Class<?> before, Class<?> after) {
        assertThat(typesOf(after)).as(mutation).isNotEqualTo(typesOf(before));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6559")
    @Test
    @DisplayName("the canonical contract of an annotation does not depend on the name of the type or on members written with their default value")
    void theCanonicalFormIgnoresNamesAndDefaults() {
        assertThat(typesOf(PlainTwin.class)).isEqualTo(typesOf(PatchedAfter.class));
        assertThat(typesOf(DefaultMembers.class)).contains("json=id").doesNotContain("|annotations=");
        assertThat(typesOf(AccessAfter.class)).contains("json=id", "|annotations=");
        assertThat(typesOf(PatchedBefore.class)).contains(JsonDeserialize.class.getName(), PatchText.class.getName());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6560")
    @Test
    @DisplayName("the deserializer of every field of SaveFields is in the contract of ledger_batch, the one tool that reaches SaveFields")
    void theDeserializersOfSaveFieldsAreInTheContractOfLedgerBatchOnly() throws NoSuchFieldException {
        Map<String, Class<?>> tools = ToolDescriptionFingerprints.productionTools();
        String record = "RECORD:" + SaveFields.class.getName();
        List<String> reaching = tools.entrySet().stream()
                .filter(tool -> ToolDescriptionFingerprints.canonicalContract(tool.getValue()).contains(record))
                .map(Map.Entry::getKey).toList();
        assertThat(reaching).containsExactly("ledger_batch");

        List<String> lines = Arrays.asList(ToolDescriptionFingerprints.canonicalContract(tools.get("ledger_batch")).split("\n"));
        int start = lines.indexOf(lines.stream().filter(line -> line.startsWith(record)).findFirst().orElseThrow());
        int deserialized = 0;
        for (RecordComponent component : SaveFields.class.getRecordComponents()) {
            JsonDeserialize annotation = SaveFields.class.getDeclaredField(component.getName())
                    .getAnnotation(JsonDeserialize.class);
            if (annotation == null) {
                continue;
            }
            deserialized++;
            String field = lines.subList(start + 1, lines.size()).stream()
                    .takeWhile(line -> line.startsWith("  "))
                    .filter(line -> line.startsWith("  FIELD:" + component.getName() + "|"))
                    .findFirst().orElseThrow();
            assertThat(field).as(component.getName())
                    .contains(JsonDeserialize.class.getName(), annotation.using().getName());
        }
        assertThat(deserialized).as("the fields of SaveFields that name a deserializer").isPositive();
    }

    // ------------------------------------------------------------------ the central processing of the served schema

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6561")
    @Test
    @DisplayName("the central processing of the served schema matches its recorded SHA-256")
    void theSchemaProcessingMatchesItsRecordedSha256() throws IOException {
        String key = ToolDescriptionFingerprints.SCHEMA_PROCESSING_KEY;
        String recorded = ToolDescriptionFingerprints.recorded().getProperty(key);
        assertThat(recorded).as("%s is recorded", key).isNotNull();
        assertThat(recorded).as("format of %s", key).matches(SHA256_HEX);

        String actual = ToolDescriptionFingerprints.computeSchemaProcessing();
        assertThat(Objects.equals(recorded, actual)).as("%s", ToolDescriptionFingerprints.schemaProcessingMismatchMessage(key))
                .isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6562")
    @Test
    @DisplayName("the fingerprint covers every class of the catalog and the reflection that shapes a served schema, and the versions of the schema libraries")
    void theSchemaProcessingCoversTheCatalogAndTheReflection() throws IOException {
        List<String> sources = ToolDescriptionFingerprints.schemaProcessingSources()
                .stream().map(file -> ToolDescriptionFingerprints.MAIN_JAVA.relativize(file).toString().replace('\\', '/'))
                .toList();

        assertThat(sources).contains("org/veridger/mcp/catalog/ToolCatalog.java", "org/veridger/mcp/catalog/SchemaDocument.java",
                "org/veridger/mcp/catalog/ResultOptions.java", "org/veridger/mcp/catalog/LiveSchema.java",
                "org/veridger/mcp/catalog/DescriptionVersions.java", "org/veridger/mcp/catalog/WorkRuleMcpFeatures.java",
                "org/veridger/mcp/reflection/ToolBindings.java",
                "org/veridger/mcp/reflection/ChoiceSlot.java", "org/veridger/mcp/reflection/CodeSlot.java")
                .doesNotContain("org/veridger/mcp/catalog/CodeRevisionPoller.java")
                .isSorted();
        for (String excluded : ToolDescriptionFingerprints.NOT_SCHEMA_PROCESSING) {
            Path file = ToolDescriptionFingerprints.MAIN_JAVA.resolve(excluded.replace('.', '/') + ".java");
            assertThat(file).as("an excluded class exists").isRegularFile();
        }
        String catalog = Files.readString(ToolDescriptionFingerprints.VERSION_CATALOG, StandardCharsets.UTF_8);
        for (String library : ToolDescriptionFingerprints.SCHEMA_LIBRARIES) {
            assertThat(catalog).as("version %s", library).containsPattern("(?m)^" + library + " = \"[^\"]+\"");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6563")
    @Test
    @DisplayName("removing the enumeration of the choices or the closing of the objects, any other edit of the processing and another schema library version change the fingerprint; line endings and the code poller do not")
    void centralSchemaMutationsChangeTheFingerprint() throws IOException {
        Map<String, String> sources = new LinkedHashMap<>();
        for (Path file : ToolDescriptionFingerprints.schemaProcessingSources()) {
            sources.put(ToolDescriptionFingerprints.MAIN_JAVA.relativize(file).toString().replace('\\', '/'),
                    Files.readString(file, StandardCharsets.UTF_8));
        }
        String catalog = Files.readString(ToolDescriptionFingerprints.VERSION_CATALOG, StandardCharsets.UTF_8);
        String before = ToolDescriptionFingerprints.computeSchemaProcessing(sources, catalog);
        assertThat(before).isEqualTo(ToolDescriptionFingerprints.computeSchemaProcessing());

        String toolCatalog = "org/veridger/mcp/catalog/ToolCatalog.java";
        String restrict = "        binding.choiceSlots().forEach(slot -> input.restrict(slot.path(), slot.values()));\n";
        String close = "        input.closeObjects();\n";
        assertThat(sources.get(toolCatalog)).contains(restrict, close);
        for (String removed : List.of(restrict, close)) {
            Map<String, String> mutated = new LinkedHashMap<>(sources);
            mutated.put(toolCatalog, sources.get(toolCatalog).replace(removed, ""));
            assertThat(ToolDescriptionFingerprints.computeSchemaProcessing(mutated, catalog)).as("without %s", removed.strip())
                    .isNotEqualTo(before);
        }
        Map<String, String> edited = new LinkedHashMap<>(sources);
        edited.put("org/veridger/mcp/catalog/SchemaDocument.java", sources.get("org/veridger/mcp/catalog/SchemaDocument.java") + " ");
        assertThat(ToolDescriptionFingerprints.computeSchemaProcessing(edited, catalog)).isNotEqualTo(before);
        Map<String, String> mutatedFeature = new LinkedHashMap<>(sources);
        String featurePath = "org/veridger/mcp/catalog/WorkRuleMcpFeatures.java";
        mutatedFeature.put(featurePath, sources.get(featurePath).replace("work_rules", "work_rules_v2"));
        assertThat(ToolDescriptionFingerprints.computeSchemaProcessing(mutatedFeature, catalog)).isNotEqualTo(before);
        Map<String, String> added = new LinkedHashMap<>(sources);
        added.put("org/veridger/mcp/catalog/Extra.java", "class Extra {}");
        assertThat(ToolDescriptionFingerprints.computeSchemaProcessing(added, catalog)).isNotEqualTo(before);
        for (String library : ToolDescriptionFingerprints.SCHEMA_LIBRARIES) {
            String other = catalog.replaceFirst("(?m)^" + library + " = \"", library + " = \"9");
            assertThat(other).isNotEqualTo(catalog);
            assertThat(ToolDescriptionFingerprints.computeSchemaProcessing(sources, other)).as(library).isNotEqualTo(before);
        }

        Map<String, String> crlf = new LinkedHashMap<>();
        sources.forEach((path, text) -> crlf.put(path, text.replace("\r\n", "\n").replace("\n", "\r\n")));
        assertThat(ToolDescriptionFingerprints.computeSchemaProcessing(crlf,
                catalog.replace("\r\n", "\n").replace("\n", "\r\n"))).isEqualTo(before);
        assertThat(ToolDescriptionFingerprints.computeSchemaProcessing(sources,
                catalog.replace("[versions]", "[versions]\nunrelated = \"1.0\"") + "\n[libraries]\nspringAi = \"0\"\n"))
                .as("only the versions table counts").isEqualTo(before);
        assertThatThrownBy(() -> ToolDescriptionFingerprints.computeSchemaProcessing(sources,
                catalog.replaceFirst("(?m)^mcpSdk = .*$", "")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("mcpSdk");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6564")
    @Test
    @DisplayName("the diagnostic of the central processing names the packages, the libraries and the key and never prints a hash")
    void theSchemaProcessingDiagnosticNeverPrintsAHash() {
        String message = ToolDescriptionFingerprints.schemaProcessingMismatchMessage(ToolDescriptionFingerprints.SCHEMA_PROCESSING_KEY);
        assertThat(message).contains("org.veridger.mcp.catalog", "org.veridger.mcp.reflection", "springAi",
                "catalog.schemaProcessing", "tool-description-fingerprints.properties", "inspectToolDescription", "every tool")
                .doesNotContainPattern("[0-9a-f]{64}");
    }
}
