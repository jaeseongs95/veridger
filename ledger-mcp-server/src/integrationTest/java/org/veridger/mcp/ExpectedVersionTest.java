// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.Seed;

/**
 * An agent sends {@code expected_version} with a deliverable that completes its target and with a change of a milestone, alone and
 * in a batch: the version reaches the ledger, so one that is out of date is told apart from one that is missing.
 */
@VeridgerKind("INT")
@McpServerTest
class ExpectedVersionTest {

    /** A write that needs the version of what it changes. */
    private record Write(String name, String tool, Call call) {

        @Override
        public String toString() {
            return name;
        }
    }

    private interface Call {

        /** The arguments with {@code version}, whose entry is absent when the version is not given. */
        Args with(Seed seed, Map<String, Long> version);
    }

    static Stream<Write> writes() {
        return Stream.of(
                new Write("ledger_record_deliverable", "ledger_record_deliverable", (seed, version) ->
                        author(given(deliverable(seed).with("reason", Scenario.REASON), version))),
                new Write("ledger_batch op=record_deliverable", "ledger_batch", (seed, version) ->
                        batch(given(deliverable(seed).with("op", "record_deliverable"), version))),
                new Write("ledger_batch op=milestone", "ledger_batch", (seed, version) ->
                        batch(given(Args.of().with("op", "milestone").with("project_id", seed.project())
                                .with("name", seed.milestone()).with("description", "decided on what I read"), version))));
    }

    private static Args deliverable(Seed seed) {
        return Args.of().with("target_entity", "issue").with("target_id", seed.issue()).with("kind", "document")
                .with("deliverable_ref", "rev-of-the-version").with("summary", "decided on what I read").with("mark_done", true)
                .with("attachment_id", seed.authorAttachment());
    }

    private static Args given(Args op, Map<String, Long> version) {
        return version.containsKey("expected_version") ? op.with("expected_version", version.get("expected_version")) : op;
    }

    private static Args batch(Args op) {
        return author(Args.of().with("default_reason", Scenario.REASON).with("ops", List.of(op)));
    }

    private static Args author(Args call) {
        return call.with("operationKey", Calls.freshKey()).with("_hostAttestation", Scenario.AUTHOR);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10111")
    @ParameterizedTest(name = "{0}")
    @MethodSource("writes")
    @DisplayName("a write with a version that is not the one of the record is VERSION_CONFLICT and one without a version names expected_version; neither writes a row")
    void aWriteNeedsTheVersionThatWasRead(Write write, McpSession session, Scenario scenario) {
        Seed seed = Seed.onDemand(session, scenario);
        seed.issue();
        seed.milestone();
        seed.authorAttachment();
        var before = Ledger.history(session, seed.project());

        ToolError stale = session.failed(write.tool(), write.call().with(seed, Map.of("expected_version", 99L)));
        ToolError missing = session.failed(write.tool(), write.call().with(seed, Map.of()));

        assertThat(stale.code()).isEqualTo("VERSION_CONFLICT");
        assertThat(missing.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(missing.issues()).extracting(ToolError.Issue::path).containsExactly(
                "ledger_batch".equals(write.tool()) ? "ops[0].expected_version" : "expected_version");
        assertThat(Ledger.history(session, seed.project())).hasSameSizeAs(before);
    }
}
