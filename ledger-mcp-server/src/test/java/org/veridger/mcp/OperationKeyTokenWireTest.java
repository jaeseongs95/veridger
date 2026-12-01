// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.security.KeyPair;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.veridger.attestation.ArgumentsDigest;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.KeyRing;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;

/**
 * OPK-010 (decision D14, D-0012), at the wire: a token that is signed for the operation key A and sent with the key B is
 * ATTESTATION_BINDING_MISMATCH on {@code operationKey} and writes nothing; the save with the key A and the same token is
 * written once, and sending it again is the stored answer.
 */
@McpServerTest
class OperationKeyTokenWireTest {

    private static final String ATTESTATION = "_hostAttestation";
    private static final String TOOL = "ledger_issue_save";

    /** The call as a hook of {@code signer} sends it: the author of {@code plain} is replaced by a token signed for it. */
    private static Args signed(Args plain, KeyPair signer, String keyId, String operationKey, Instant issuedAt) {
        Map<String, Object> call = new LinkedHashMap<>(plain.values());
        String author = (String) call.get(ATTESTATION);
        String digest = ArgumentsDigest.of(call);
        call.put(ATTESTATION, KeyRing.token(signer, keyId, author, TOOL, operationKey, digest, issuedAt));
        return new Args(call);
    }

    private static Args issueCall(Scenario scenario, String author, String operationKey) {
        return Args.of().with("project_id", scenario.projectId()).with("title", "bound to its key").with("category", "ARC")
                .with("severity", "P2").with("symptom", "symptom of bound").with("root_cause", "cause of bound")
                .with("reason", Scenario.REASON).with("operationKey", operationKey).with(ATTESTATION, author);
    }

    @Test
    @DisplayName("OPK-010: a token signed for the operation key A sent with the key B is ATTESTATION_BINDING_MISMATCH with details.field=operationKey and nothing written; the save with the key A and the same token is written once")
    void opk010_aTokenOfOneKeyCannotCarryAnother(McpSession session, Scenario scenario, @Autowired KeyRing keys) {
        String author = scenario.actorWith("hk", "issue");
        keys.enroll();
        Instant now = keys.clock().instant();
        String keyA = UUID.randomUUID().toString();
        String keyB = UUID.randomUUID().toString();
        Args forA = signed(issueCall(scenario, author, keyA), keys.host(), keys.keyId(), keyA, now);
        int before = Ledger.history(session, scenario.projectId()).size();

        // the same token, the call carries the key B
        CallToolResult withB = session.callUnsigned(TOOL, forA.with("operationKey", keyB));
        assertThat(withB.isError()).isTrue();
        ToolError error = session.error(withB);
        assertThat(error.code()).isEqualTo("ATTESTATION_BINDING_MISMATCH");
        assertThat(error.details()).containsEntry("field", List.of("operationKey"));
        assertThat(Ledger.history(session, scenario.projectId())).hasSize(before);

        // the call that the token was signed for
        CallToolResult withA = session.callUnsigned(TOOL, forA);
        assertThat(withA.isError()).as("the save with the key A: %s", withA.content()).isFalse();
        assertThat(Ledger.history(session, scenario.projectId())).hasSize(before + 1);

        // sent again: the stored answer, no second row
        CallToolResult again = session.callUnsigned(TOOL, forA);
        assertThat(again.isError()).isFalse();
        assertThat(again.structuredContent()).isEqualTo(withA.structuredContent());
        assertThat(Ledger.history(session, scenario.projectId())).hasSize(before + 1);
    }
}
