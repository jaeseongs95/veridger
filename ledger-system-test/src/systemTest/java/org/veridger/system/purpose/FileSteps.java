// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.system.purpose.Session.with;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.veridger.system.InstalledProduct;
import org.veridger.testing.Waits;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Sends a file to the ledger in the steps of the guide: the plan of the command line, the ticket of the tool, the file, the call. */
record FileSteps(InstalledProduct product, Session session, String project) {

    /** Sends the file and has the server read it in the call that names it. */
    JsonNode upload(String tool, String command, Path file, Map<String, Object> input) throws IOException {
        return session.does(tool, send(tool, command, file, input));
    }

    /**
     * Sends the file and has the server read it by itself: the call is answered while the work waits, and the same call, under
     * the same operation key, is sent until it answers with the end of the work.
     */
    JsonNode inBackground(String tool, String command, Path file, Map<String, Object> input)
            throws IOException, InterruptedException {
        return done(tool, background(tool, command, file, input));
    }

    /** The call that has the server read the file by itself, once the file is sent. */
    Map<String, Object> background(String tool, String command, Path file, Map<String, Object> input) throws IOException {
        return with(send(tool, command, file, input), Map.of("background", true, "operationKey", UUID.randomUUID().toString()));
    }

    /** Sends such a call, which is taken in, and sends it again until its work is done; answers the answer of the end. */
    JsonNode done(String tool, Map<String, Object> call) throws InterruptedException {
        AtomicReference<JsonNode> answer = new AtomicReference<>(session.does(tool, call));
        assertThat(answer.get().path("background").path("state").asString()).isEqualTo("WAITING");
        Waits.untilOrFail("the end of the work of " + tool, Duration.ofSeconds(60), () -> {
            answer.set(session.does(tool, call));
            return answer.get().path("background").isMissingNode();
        });
        return answer.get();
    }

    /** Stages and sends the file, and answers the call that reads it. */
    private Map<String, Object> send(String tool, String command, Path file, Map<String, Object> input) throws IOException {
        JsonMapper mapper = JsonMapper.builder().build();
        JsonNode plan = mapper.readTree(product.cli(command, "plan", file.toString()));
        Map<String, Object> announced = new LinkedHashMap<>();
        plan.forEachEntry((name, value) -> {
            if (List.of("size", "sha256", "format").contains(name)) {
                announced.put(name, value);
            }
        });
        Map<String, Object> call = with(input, Map.of("project_id", project, "reason", Session.REASON));
        JsonNode staged = session.does(tool, with(call, Map.of("upload", announced)));
        Path staging = Files.writeString(file.resolveSibling(tool + ".json"), mapper.writeValueAsString(staged), StandardCharsets.UTF_8);
        product.cli(command, "send", file.toString(), "--staging=" + staging, "--url=" + product.mcpAddress());
        return with(call, Map.of("ingest_id", staged.path("upload").path("ingest_id").asString()));
    }
}
