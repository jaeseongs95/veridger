// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.security.KeyPair;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.TestKeyRing;
import org.veridger.attestation.PublicKeys;
import tools.jackson.databind.json.JsonMapper;

/** The host keys of the JSON API: registering what a PC printed after the comparison of the fingerprint, listing, revoking. */
@VeridgerKind("INT")
@AdminTest
@ExtendWith(OutputCaptureExtension.class)
class HostKeysApiTest {

    /** The logger of Spring that writes the requests it read, at TRACE in full. */
    private static final String REQUEST_LOG = "org.springframework.web";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private JsonMapper json;

    @Autowired
    private LoggingSystem logging;

    private record Body(String label, String publicKey, String fingerprint) {
    }

    private static String newLabel() {
        return "api-pc-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static String text(KeyPair pair) {
        return PublicKeys.encode(pair.getPublic());
    }

    private static String fingerprint(KeyPair pair) {
        return PublicKeys.fingerprint(pair.getPublic());
    }

    private static ResultActions post(Browser owner, String address, String body) throws Exception {
        return owner.perform(owner.json(address, owner.csrfOf("/grants"), body));
    }

    private ResultActions register(Browser owner, String label, String key, String fingerprint) throws Exception {
        return post(owner, "/api/host-keys", json.writeValueAsString(new Body(label, key, fingerprint)));
    }

    private static ResultActions list(Browser owner) throws Exception {
        return owner.perform(owner.get("/api/host-keys").accept(MediaType.APPLICATION_JSON)).andExpect(status().isOk());
    }

    /** Every row of the label, closed ones included. */
    private List<@Nullable String> stored(String label) {
        return jdbc.sql("SELECT public_key FROM host_key WHERE label = :label").param("label", label).query(String.class)
                .list();
    }

    private List<@Nullable String> audited(String label) {
        return jdbc.sql("SELECT operation || ' ' || actor FROM owner_audit WHERE subject = :label ORDER BY id")
                .param("label", label).query(String.class).list();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10198")
    @Test
    @DisplayName("a public key is registered under its label by the signed-in owner and listed with its fingerprint and who"
            + " registered it, without the key; the same registration again changes nothing and is 200, not 201")
    void registersAndLists() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        KeyPair pair = TestKeyRing.newPair();
        String label = newLabel();

        register(owner, label, text(pair), fingerprint(pair)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.label").value(label)).andExpect(jsonPath("$.fingerprint").value(fingerprint(pair)))
                .andExpect(jsonPath("$.created").value(true)).andExpect(jsonPath("$.server").doesNotExist());
        register(owner, label, text(pair), fingerprint(pair)).andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(false));

        assertThat(stored(label)).containsExactly(text(pair));
        assertThat(audited(label)).containsExactly("HOST_KEY_REGISTERED token:owner");
        String listed = "$.hostKeys[?(@.label == '" + label + "')]";
        String all = list(owner).andExpect(jsonPath(listed + ".fingerprint").value(fingerprint(pair)))
                .andExpect(jsonPath(listed + ".registeredBy").value("token:owner"))
                .andExpect(jsonPath(listed + ".registeredAt").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        assertThat(all).doesNotContain(text(pair));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10199")
    @Test
    @DisplayName("the three lines that the hook command printed are registered in place of the key, and the answer names the"
            + " server they were printed for")
    void registersTheBlock() throws Exception {
        KeyPair pair = TestKeyRing.newPair();
        String label = newLabel();

        register(Browser.signedIn(mvc), label, "server: test.ledger\npublic-key: " + text(pair) + "\nfingerprint: "
                + fingerprint(pair) + "\n", fingerprint(pair)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.server").value("test.ledger"));

        assertThat(stored(label)).containsExactly(text(pair));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10200")
    @Test
    @DisplayName("a fingerprint that is missing or of another key, a bad label and a key that is live under another label are"
            + " refused by the name of the input or as a conflict, and nothing is registered")
    void refuses() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        KeyPair pair = TestKeyRing.newPair();
        String key = text(pair);
        String label = newLabel();

        post(owner, "/api/host-keys", "{\"label\": \"" + label + "\", \"publicKey\": \"" + key + "\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].path").value("fingerprint"));
        String wrong = register(owner, label, key, fingerprint(TestKeyRing.newPair())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].path").value("fingerprint")).andReturn().getResponse().getContentAsString();
        assertThat(wrong).contains(fingerprint(pair));
        register(owner, "not a label", key, fingerprint(pair)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].path").value("label"));
        assertThat(stored(label)).isEmpty();

        String holder = newLabel();
        register(owner, holder, key, fingerprint(pair)).andExpect(status().isCreated());
        register(owner, label, key, fingerprint(pair)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_KEY"));
        assertThat(stored(label)).isEmpty();
        assertThat(audited(label)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10201")
    @Test
    @DisplayName("a private key, alone, as PEM or in the lines of the hook command, is refused as no public key and is neither"
            + " stored nor in the answer nor in the log, also when the requests are logged")
    void aPrivateKeyLeavesNoTrace(CapturedOutput log) throws Exception {
        Browser owner = Browser.signedIn(mvc);
        KeyPair pair = TestKeyRing.newPair();
        String secret = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        String label = newLabel();

        logging.setLogLevel(REQUEST_LOG, LogLevel.TRACE);
        try {
            for (String key : List.of(secret, "-----BEGIN PRIVATE KEY-----\n" + secret + "\n-----END PRIVATE KEY-----\n",
                    "server: ledger\npublic-key: " + secret + "\nfingerprint: " + fingerprint(pair) + "\n")) {
                String answer = register(owner, label, key, fingerprint(pair)).andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.errors[0].path").value("publicKey"))
                        .andReturn().getResponse().getContentAsString();
                assertThat(answer).doesNotContain(secret);
            }
        } finally {
            logging.setLogLevel(REQUEST_LOG, null);
        }

        assertThat(log.getAll()).as("the requests were logged").contains("RegisterRequest").doesNotContain(secret);
        assertThat(stored(label)).isEmpty();
        assertThat(audited(label)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10202")
    @Test
    @DisplayName("a key is revoked by its label or its fingerprint: it leaves the list, its row stays, and revoking it again is"
            + " 404 NOT_FOUND")
    void revokes() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        KeyPair byLabel = TestKeyRing.newPair();
        KeyPair byFingerprint = TestKeyRing.newPair();
        String first = newLabel() + ".home";
        String second = newLabel();
        register(owner, first, text(byLabel), fingerprint(byLabel)).andExpect(status().isCreated());
        register(owner, second, text(byFingerprint), fingerprint(byFingerprint)).andExpect(status().isCreated());

        post(owner, "/api/host-keys/" + first + "/revoke", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.label").value(first)).andExpect(jsonPath("$.fingerprint").value(fingerprint(byLabel)));
        post(owner, "/api/host-keys/" + fingerprint(byFingerprint) + "/revoke", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.label").value(second));
        post(owner, "/api/host-keys/" + first + "/revoke", "").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));

        assertThat(list(owner).andReturn().getResponse().getContentAsString()).doesNotContain(first, second);
        assertThat(stored(first)).hasSize(1);
        assertThat(audited(first)).containsExactly("HOST_KEY_REGISTERED token:owner", "HOST_KEY_REVOKED token:owner");
    }
}
