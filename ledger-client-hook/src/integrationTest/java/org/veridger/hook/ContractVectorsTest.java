// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ContractVectors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * HK-042, HK-043, HK-056: the contract vectors of the author format, of the ledger tool names and of the arguments digest. The hook (its own
 * program, which shares only the attestation module with the server) and the server are two programs that each define these; the vector files of the test fixture
 * of {@code ledger-attestation} are what both are tested against (the server side runs the same files).
 */
@VeridgerKind("INT")
@ExtendWith(HookExtension.class)
class ContractVectorsTest {

    private static JsonNode vectors(String resource) {
        return Json.MAPPER.readTree(ContractVectors.read(resource));
    }

    private static List<String> texts(JsonNode array) {
        List<String> texts = new ArrayList<>();
        array.forEach(node -> texts.add(node.stringValue()));
        return texts;
    }

    // ---------------------------------------------------------------- HK-042 author

    static Stream<Arguments> validAuthors() {
        return texts(vectors(ContractVectors.AUTHORS).path("valid")).stream()
                .map(text -> Arguments.argumentSet(abbreviated(text), text));
    }

    /** The invalid vectors; a JSON null is the Java null (no author at all). */
    static Stream<Arguments> invalidAuthors() {
        List<Arguments> cases = new ArrayList<>();
        vectors(ContractVectors.AUTHORS).path("invalid").forEach(node -> {
            String value = node.path("value").isNull() ? null : node.path("value").stringValue();
            cases.add(Arguments.argumentSet(node.path("why").stringValue(), value));
        });
        return cases.stream();
    }

    private static String abbreviated(String text) {
        return text.length() > 40 ? text.substring(0, 37) + "... (" + text.length() + ")" : text;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9332")
    @ParameterizedTest
    @MethodSource("validAuthors")
    @DisplayName("HK-042 every valid author vector is an Author, and its parts put together give the vector back")
    void everyValidVectorIsAnAuthor(String text) {
        Author author = Author.parse(text).orElseThrow(() -> new AssertionError("not accepted: " + text));
        assertThat(author.value()).isEqualTo(text);
        assertThat(author.vendor() + ":" + author.session().value()).isEqualTo(text);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9333")
    @ParameterizedTest
    @MethodSource("invalidAuthors")
    @DisplayName("HK-042 no invalid author vector is an Author (the whole text counts, nothing is trimmed)")
    void noInvalidVectorIsAnAuthor(String text) {
        assertThat(Author.parse(text)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9334")
    @Test
    @DisplayName("HK-042 the value refuses what the format refuses: its compact constructor checks the vendor and the owner rule")
    void theValueChecksItself() {
        HostId session = new HostId("abc");
        assertThatThrownBy(() -> new Author("Claude", session)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Author("", session)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Author("user", session)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HostId("a b")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HostId("")).isInstanceOf(IllegalArgumentException.class);
        assertThat(new Author("user", new HostId("owner")).value()).isEqualTo("user:owner");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9335")
    @Test
    @DisplayName("HK-042 the author of a vendor and a host id is <vendor prefix>:<host id>, and the three prefixes are claude, codex, gemini")
    void authorOfAVendorAndAHostId() {
        HostId id = new HostId("parent-1234_ab.cd");
        assertThat(Author.of(Vendor.CLAUDE, id).value()).isEqualTo("claude:parent-1234_ab.cd");
        assertThat(Author.of(Vendor.CODEX, id).value()).isEqualTo("codex:parent-1234_ab.cd");
        assertThat(Author.of(Vendor.GEMINI, id).value()).isEqualTo("gemini:parent-1234_ab.cd");
        for (Vendor vendor : Vendor.values()) {
            assertThat(Author.parse(Author.of(vendor, id).value())).as(vendor.name()).isPresent();
        }
    }

    // ---------------------------------------------------------------- HK-043 tool names

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9336")
    @Test
    @DisplayName("HK-043 the attested tools of the hook are exactly the 23 write, 5 attachment, and 21 read tool vectors (49 total), in the same order")
    void writeToolsAreTheVectors() {
        JsonNode tools = vectors(ContractVectors.WRITE_TOOLS);
        List<String> expected = new ArrayList<>(texts(tools.path("write")));
        expected.addAll(texts(tools.path("attachment")));
        expected.addAll(texts(tools.path("read")));
        assertThat(Arrays.stream(WriteTool.values()).map(WriteTool::canonicalName).toList()).isEqualTo(expected);
        assertThat(expected).hasSize(49);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9792")
    @Test
    @DisplayName("HK-043 the tool lists that the hook tests write out are the write, read, and attachment tool vectors, each as a set")
    void theWrittenOutToolListsAreTheVectors() {
        JsonNode tools = vectors(ContractVectors.WRITE_TOOLS);
        assertThat(Hosts.WRITE_OPS.stream().map(Hosts::canonical)).doesNotHaveDuplicates()
                .containsExactlyInAnyOrderElementsOf(texts(tools.path("write")));
        assertThat(Hosts.READ_OPS.stream().map(Hosts::canonical)).doesNotHaveDuplicates()
                .containsExactlyInAnyOrderElementsOf(texts(tools.path("read")));
        assertThat(Hosts.ARTIFACT_OPS.stream().map(Hosts::canonical)).doesNotHaveDuplicates()
                .containsExactlyInAnyOrderElementsOf(texts(tools.path("attachment")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9337")
    @Test
    @DisplayName("HK-043 ATA-021 the attestation of an attachment tool is issued for its snake_case name, and whoami, rule_drafts, attachments, and read tools carry no operation key")
    void attachmentToolsAreSnakeCaseAndHaveNoOperationKey() {
        JsonNode tools = vectors(ContractVectors.WRITE_TOOLS);
        List<String> attachment = texts(tools.path("attachment"));
        assertThat(attachment).containsExactly("artifact_begin", "artifact_chunk", "artifact_finish", "artifact_status", "artifact_read");
        for (String name : attachment) {
            assertThat(WriteTool.ofName(name)).as(name).isPresent();
            assertThat(WriteTool.ofName(name).orElseThrow().canonicalName()).isEqualTo(name);
            assertThat(WriteTool.ofName(name).orElseThrow().carriesOperationKey()).as(name).isFalse();
        }
        List<String> expectedKeyless = new ArrayList<>(List.of("ledger_whoami", "ledger_rule_drafts"));
        expectedKeyless.addAll(attachment);
        expectedKeyless.addAll(texts(tools.path("read")));
        assertThat(Arrays.stream(WriteTool.values()).filter(tool -> !tool.carriesOperationKey()).map(WriteTool::canonicalName))
                .containsExactlyElementsOf(expectedKeyless);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9338")
    @Test
    @DisplayName("OPK-016 the contract vectors name the twenty-one ledger write tools that carry the operationKey: WriteTool.carriesOperationKey() is true for exactly those (the twenty-three write vectors minus ledger_whoami and ledger_rule_drafts) and false for whoami, rule_drafts, the five attachment tools and all twenty-one read tools")
    void exactlyTheKeyedLedgerWriteToolsCarryTheOperationKey() {
        JsonNode tools = vectors(ContractVectors.WRITE_TOOLS);
        List<String> keyed = new ArrayList<>(texts(tools.path("write")));
        assertThat(keyed.remove("ledger_whoami")).isTrue();
        assertThat(keyed.remove("ledger_rule_drafts")).isTrue();
        assertThat(keyed).containsExactly("ledger_issue_save", "ledger_spec_save", "ledger_task_save", "ledger_criterion_save",
                "ledger_transition", "ledger_record_deliverable", "ledger_record_case", "ledger_record_verification",
                "ledger_link", "ledger_correct", "ledger_batch", "ledger_review", "ledger_review_correct",
                "ledger_adr_save", "ledger_test_case_save", "ledger_test_sync", "ledger_test_results",
                "ledger_rule_propose", "ledger_rules_ack", "ledger_rule_decide", "ledger_rules_publish");
        for (String name : keyed) {
            assertThat(WriteTool.ofName(name).orElseThrow().carriesOperationKey()).as(name).isTrue();
        }
        assertThat(Arrays.stream(WriteTool.values()).filter(WriteTool::carriesOperationKey).map(WriteTool::canonicalName))
                .containsExactlyElementsOf(keyed);
        assertThat(WriteTool.WHOAMI.carriesOperationKey()).isFalse();
        assertThat(WriteTool.RULE_DRAFTS.carriesOperationKey()).isFalse();
        for (String name : texts(tools.path("attachment"))) {
            assertThat(WriteTool.ofName(name).orElseThrow().carriesOperationKey()).as(name).isFalse();
        }
        for (String read : texts(tools.path("read"))) {
            assertThat(WriteTool.ofName(read)).as(read + " is attested by the hook").isPresent();
            assertThat(WriteTool.ofName(read).orElseThrow().carriesOperationKey()).as(read + " carries no operation key")
                    .isFalse();
        }
        // the vector file speaks of the operationKey and no longer of a request id
        assertThat(tools.path("description").stringValue()).contains("operationKey").doesNotContainIgnoringCase("request_id");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9339")
    @Test
    @DisplayName("OPK-022 the vector lists operationKeyClaim and operationKeyArgument: carriesOperationKey() is true exactly for operationKeyClaim; operationKeyArgument is operationKeyClaim plus artifact_begin; both only name write or attachment tools")
    void theOperationKeyListsMatchTheHook() {
        JsonNode tools = vectors(ContractVectors.WRITE_TOOLS);
        List<String> claim = texts(tools.path("operationKeyClaim"));
        List<String> argument = texts(tools.path("operationKeyArgument"));
        List<String> known = new ArrayList<>(texts(tools.path("write")));
        known.addAll(texts(tools.path("attachment")));

        assertThat(claim).as("operationKeyClaim is in the file").hasSize(21).doesNotHaveDuplicates();
        assertThat(argument).as("operationKeyArgument is in the file").hasSize(22).doesNotHaveDuplicates();
        assertThat(known).containsAll(claim).containsAll(argument);
        assertThat(claim).doesNotContain("ledger_whoami", "ledger_rule_drafts", "artifact_begin", "artifact_chunk",
                "artifact_finish", "artifact_status", "artifact_read");

        assertThat(Arrays.stream(WriteTool.values()).filter(WriteTool::carriesOperationKey).map(WriteTool::canonicalName))
                .containsExactlyInAnyOrderElementsOf(claim);
        for (String name : known) {
            assertThat(WriteTool.ofName(name).orElseThrow().carriesOperationKey()).as(name).isEqualTo(claim.contains(name));
        }

        List<String> expectedArgument = new ArrayList<>(claim);
        expectedArgument.add("artifact_begin");
        assertThat(argument).containsExactlyInAnyOrderElementsOf(expectedArgument);
        // the one tool that takes the argument without having it in its claim is artifact_begin
        assertThat(argument.stream().filter(name -> !claim.contains(name))).containsExactly("artifact_begin");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9340")
    @Test
    @DisplayName("HK-043 every read tool vector is attested by the hook without an operationKey")
    void readToolsAreAttestedWithoutOperationKey() {
        for (String read : texts(vectors(ContractVectors.WRITE_TOOLS).path("read"))) {
            assertThat(read).startsWith("ledger_");
            assertThat(WriteTool.ofName(read)).as(read).isPresent();
            assertThat(WriteTool.ofName(read).orElseThrow().carriesOperationKey()).as(read).isFalse();
            assertThat(WriteTool.ofName(read.substring("ledger_".length()))).as(read).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9341")
    @Test
    @DisplayName("HK-043 the download tool vectors are no write tools of the hook: the ticket of artifact_read authorizes them, so the hook never signs them")
    void downloadToolsAreNotWriteTools() {
        List<String> download = texts(vectors(ContractVectors.WRITE_TOOLS).path("download"));
        assertThat(download).containsExactly("artifact_download_chunk");
        for (String name : download) {
            assertThat(WriteTool.ofName(name)).as(name).isEmpty();
        }
    }

    // ---------------------------------------------------------------- HK-056 arguments digest

    /** One entry of the digest vector file: the arguments of a call as a tree (a chunk is built from its unit) and the digest. */
    private record DigestVector(String name, JsonNode arguments, String digest) {
        @Override
        public String toString() {
            return name;
        }
    }

    private record ChunkArguments(String uploadId, int sequence, String data) {}

    private static List<DigestVector> digestVectors() {
        List<DigestVector> all = new ArrayList<>();
        vectors(ContractVectors.ARGUMENTS_DIGESTS).path("vectors").forEach(node -> {
            JsonNode arguments;
            if (node.has("chunk")) {
                JsonNode chunk = node.path("chunk");
                String data = chunk.path("unit").stringValue().repeat(chunk.path("units").intValue());
                arguments = Json.tree(new ChunkArguments(chunk.path("uploadId").stringValue(),
                        chunk.path("sequence").intValue(), data));
            } else {
                arguments = Json.of(node.path("arguments").stringValue());
            }
            all.add(new DigestVector(node.path("name").stringValue(), arguments, node.path("digest").stringValue()));
        });
        return all;
    }

    static Stream<Arguments> digestVectorCases() {
        return Hosts.cross(digestVectors());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9342")
    @ParameterizedTest
    @MethodSource("digestVectorCases")
    @DisplayName("HK-056 the arguments digest of the token that the hook signs is the digest of the contract vector, the one the server computes from the same arguments (an attachment chunk of 349504 characters included; the vector that holds the reserved member is sent without it, the hook refuses a call that carries it)")
    void tokenDigestIsTheVectorDigest(HostScenario host, DigestVector vector, HookFixture fixture) {
        ObjectNode sent = ((ObjectNode) vector.arguments()).deepCopy();
        sent.remove(Json.RESERVED_KEY);
        String op = sent.has("uploadId") ? "artifact_chunk" : "issue_save";
        Run run = fixture.runClean(host, host.event(host.toolName(op), sent));
        Attestations.Stamp stamp = fixture.stamp(host, op, sent, run);
        assertThat(stamp.claims().argumentsDigest()).isEqualTo(vector.digest());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9343")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-056 the vector file holds the reserved member in one vector: sent as it is, the hook refuses it and signs nothing")
    void theVectorWithTheReservedMemberIsRefused(HostScenario host, HookFixture fixture) {
        DigestVector reserved = digestVectors().stream().filter(vector -> vector.arguments().has(Json.RESERVED_KEY))
                .findFirst().orElseThrow();
        Run run = fixture.runClean(host, host.event(host.toolName("issue_save"), reserved.arguments()));
        assertThat(run.document()).isEqualTo(host.denied(Refusal.RESERVED_FIELD));
        assertThat(fixture.keyDirectory()).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9344")
    @Test
    @DisplayName("HK-043 the vector files are UTF-8 JSON that the hook tests can read")
    void vectorFilesAreReadable() {
        assertThat(StandardCharsets.UTF_8.decode(ByteBuffer.wrap(ContractVectors.read(ContractVectors.AUTHORS))).toString()).contains("claude:abc");
        assertThat(StandardCharsets.UTF_8.decode(ByteBuffer.wrap(ContractVectors.read(ContractVectors.WRITE_TOOLS))).toString())
                .contains("ledger_issue_save");
    }
}
