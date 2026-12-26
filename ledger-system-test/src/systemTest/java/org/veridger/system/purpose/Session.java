// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import org.veridger.system.InstalledProduct;
import tools.jackson.databind.JsonNode;

/**
 * One session of an agent in a project: its calls are signed by the hook as this session and no other, or go over the connection
 * that the session opened when it signed in with OAuth.
 *
 * @param uploaded the files that it gives as evidence, by their text: each is uploaded once, for the first record that needs it
 */
public record Session(InstalledProduct product, String vendor, String id, String project, Map<String, String> uploaded) {

    /** A session that has uploaded nothing yet. */
    Session(InstalledProduct product, String vendor, String id, String project) {
        this(product, vendor, id, project, new HashMap<>());
    }

    /** The reason that a call gives when the test has nothing particular to say. */
    static final String REASON = "This step is part of the work on the cart";

    /** The name that the ledger records for what the session does. */
    String author() {
        return vendor + ":" + id;
    }

    /** The answer of a call that may be refused; a write without an operation key gets one of its own. */
    Answer ask(String tool, Map<String, ?> input) {
        Map<String, Object> keyed = new LinkedHashMap<>(input);
        if (product.tools().get(tool).contains("operationKey")) {
            keyed.putIfAbsent("operationKey", UUID.randomUUID().toString());
        }
        return new Answer(tool, product.call(vendor, id, tool, keyed));
    }

    /** The data of a call that has to succeed. */
    JsonNode does(String tool, Map<String, ?> input) {
        return ask(tool, input).data();
    }

    /** The answer of several operations that are done together or not at all. */
    Answer batch(List<Map<String, Object>> operations) {
        return ask("ledger_batch", Map.of("ops", operations, "default_reason", REASON));
    }

    /** Creates a record of the project and answers its id. */
    String creates(Unit unit) {
        return does(unit.saveTool(), with(unit.fields(), Map.of("project_id", project, "reason", REASON))).path("id").asString();
    }

    /** Changes fields of a record. */
    JsonNode edits(Unit unit, String record, Map<String, ?> fields) {
        return does(unit.saveTool(), with(fields, Map.of("id", record, "expected_version", version(record), "reason", REASON)));
    }

    String state(String record) {
        return row(record).path("state").asString();
    }

    /** The project that a record is in. */
    String projectOf(String record) {
        return row(record).path("project_id").asString();
    }

    long version(String record) {
        return row(record).path("version").asLong();
    }

    /** The version of a milestone of the project, as the list of the milestones shows it. */
    long milestoneVersion(String name) {
        return does("ledger_projects", Map.of("project", project, "include_milestones", true)).path("items").get(0).path("milestones")
                .valueStream().filter(milestone -> milestone.path("name").asString().equals(name)).findFirst().orElseThrow()
                .path("version").asLong(-1);
    }

    private JsonNode row(String record) {
        return does("ledger_get", Map.of("ids", List.of(record))).path("items").get(0);
    }

    /** The whole record as its own tool shows it. */
    JsonNode reads(Unit unit, String record) {
        return does("ledger_" + unit.token(), Map.of("id", record));
    }

    /** Records how the work was checked, with one item of the outcome, and answers the history entry of the record. */
    long checks(Unit unit, String record, String outcome) {
        return does("ledger_record_verification", check(unit, record, outcome)).path("history_id").asLong();
    }

    /** What {@link #checks} records, for a call that is sent another way. */
    Map<String, Object> check(Unit unit, String record, String outcome) {
        return Map.of("project_id", project, "targets", List.of(Map.of("entity", unit.token(), "id", record)),
                "method_summary", "Opened a discounted cart", "items", List.of(checkItem(outcome)), "result", outcome, "reason", REASON);
    }

    static Map<String, Object> checkItem(String outcome) {
        return Map.of("what", "The total of a discounted cart", "how", "Opened the cart", "expected", "90",
                "actual", "PASS".equals(outcome) ? "90" : "100", "outcome", outcome);
    }

    /** Records what the work produced; {@code more} says whether that reports the work as done, and gives the evidence. */
    Answer delivers(Unit unit, String record, Map<String, ?> more) {
        return ask("ledger_record_deliverable", with(deliverable(unit, record), more));
    }

    /** The deliverable that {@link #delivers} records, under a name of its own; it asks for the completion of its record. */
    Map<String, Object> deliverable(Unit unit, String record) {
        return deliverable(unit, record, version(record));
    }

    /** Like {@link #deliverable(Unit, String)}, for a session that names the version of the record without reading it. */
    static Map<String, Object> deliverable(Unit unit, String record, long version) {
        return Map.of("target_entity", unit.token(), "target_id", record, "kind", "code_change", "deliverable_ref",
                "change-" + UUID.randomUUID(), "summary", "The total subtracts the discount", "mark_done", true,
                "expected_version", version, "reason", REASON);
    }

    /** Reports the work as done in the way of the guide: a check that passed, then the deliverable with its evidence. */
    void finishes(Unit unit, String record) {
        checks(unit, record, "PASS");
        delivers(unit, record, Map.of("attachment_id", evidence())).data();
        assertThat(state(record)).as("the state of the reported %s", unit.token()).isEqualTo(unit.reported());
    }

    /** Asks for another state of a record as the one who works on it. */
    Answer moves(Unit unit, String record, String state, Map<String, ?> more) {
        return ask("ledger_transition", with(transition(unit, record, state), more));
    }

    /** Creates a task under a name of its own; only such a task can move to another project. */
    String createsNamedTask(String name) {
        return does(Unit.TASK.saveTool(), with(Unit.TASK.fields(), Map.of("project_id", project, "id", name, "reason", REASON)))
                .path("id").asString();
    }

    /** Asks for a task to go to another project. */
    Answer takesTask(String task, String target) {
        return ask(Unit.TASK.saveTool(), Map.of("project_id", target, "id", task, "expected_version", version(task),
                "reason", REASON));
    }

    /** Asks for another state of a record as its reviewer. */
    Answer reviews(Unit unit, String record, String state, String attachment) {
        return ask("ledger_review", with(transition(unit, record, state), Map.of("attachment_id", attachment)));
    }

    /** The change of state that {@link #moves} and {@link #reviews} ask for. */
    Map<String, Object> transition(Unit unit, String record, String state) {
        return Map.of("entity", unit.token(), "id", record, "expected_version", version(record), "to", state, "reason", REASON);
    }

    /** The entry of the history that completed the task. */
    JsonNode completion(String task) {
        return history(task).valueStream().filter(entry -> "COMPLETED".equals(entry.path("to_state").asString(""))).findFirst()
                .orElseThrow();
    }

    /** The history of one record from its first entry on. */
    JsonNode history(String record) {
        return does("ledger_history", Map.of("entity_id", record, "include_before", true)).path("items");
    }

    /** The file that this session gives as evidence when the test does not say what it shows. */
    String evidence() {
        return evidence("The total of the cart is 90");
    }

    /**
     * A file of this session, uploaded to its end: the id to give as evidence. The id of the upload, which only this session was told,
     * is what lets its bytes in, so a session whose calls the hook signs sends them without a signature.
     */
    String evidence(String text) {
        return uploaded.computeIfAbsent(text, file -> upload(file, InstalledProduct.OAUTH.equals(vendor) ? this::ask
                : (tool, input) -> new Answer(tool, product.send(tool, input))));
    }

    /** The file of {@link #evidence()}, with the bytes signed by the hook too, as a host sends them. */
    String signedEvidence() {
        return uploaded.computeIfAbsent("The total of the cart is 90", file -> upload(file, this::ask));
    }

    private String upload(String text, BiFunction<String, Map<String, ?>, Answer> transfer) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        JsonNode begun = begin(bytes);
        transfer.apply("artifact_chunk", Map.of("uploadId", begun.path("files").get(0).path("uploadId").asString(), "sequence", 0,
                "data", Base64.getEncoder().encodeToString(bytes), "chunkSha256", sha256(bytes))).data();
        String attachment = begun.path("attachmentId").asString();
        does("artifact_finish", Map.of("attachmentId", attachment));
        return attachment;
    }

    /** A file that is announced and never sent. */
    String unfinishedEvidence() {
        return begin("The total of the cart is 90".getBytes(StandardCharsets.UTF_8)).path("attachmentId").asString();
    }

    /** Announces a file of these bytes; the answer has the upload that takes them. */
    JsonNode begin(byte[] bytes) {
        return does("artifact_begin", Map.of("files", List.of(Map.of("fileName", "evidence.txt", "mediaType", "text/plain",
                "size", bytes.length, "sha256", sha256(bytes)))));
    }

    /** One operation of {@link #batch}: the input of the tool of that name. */
    static Map<String, Object> operation(String name, Map<String, ?> input) {
        return with(input, Map.of("op", name));
    }

    static Map<String, Object> with(Map<String, ?> input, Map<String, ?> more) {
        Map<String, Object> all = new LinkedHashMap<>(input);
        all.putAll(more);
        return all;
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("every Java has SHA-256", impossible);
        }
    }

    /** What the server answered: the data of a call that was done, or its refusal. */
    record Answer(String tool, JsonNode envelope) {

        JsonNode data() {
            assertThat(envelope.path("ok").asBoolean()).as("%s was refused: %s", tool, envelope).isTrue();
            return envelope.path("data");
        }

        /** The code of the refusal; a call that was done fails the test. */
        String refusal() {
            assertThat(envelope.path("ok").asBoolean()).as("%s has to be refused, and was done: %s", tool, envelope).isFalse();
            return envelope.path("error").path("code").asString();
        }
    }
}
