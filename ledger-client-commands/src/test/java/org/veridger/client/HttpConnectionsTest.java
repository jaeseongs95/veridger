// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.OutputStream;
import java.net.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.FailureException;
import org.veridger.hookclient.CommandRequest;

/** The certificates and the proxy that a caller gives with the system properties of Java. */
@VeridgerKind("UNIT")
class HttpConnectionsTest {

    private final HttpClient ofThisProcess = HttpConnections.clientOfThisProcess();

    @TempDir
    Path folder;

    @AfterEach
    void closeTheClientOfThisProcess() {
        ofThisProcess.close();
    }

    private CommandRequest with(Map<String, String> properties) {
        return new CommandRequest(List.of("tests-status"), folder.toString(), "en", Map.of(), properties, "");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7922")
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "https.proxyHost=proxy https.proxyPort=8443 | https://ledger.example/ | proxy:8443",
            "https.proxyHost=proxy https.proxyPort=8443 | http://ledger.example/ | ",
            "https.proxyHost=proxy | https://ledger.example/ | proxy:443",
            "http.proxyHost=proxy | http://ledger.example/ | proxy:80",
            "proxyHost=any proxyPort=3128 | https://ledger.example/ | any:3128",
            "https.proxyHost=proxy proxyPort=3128 | https://ledger.example/ | proxy:3128",
            "https.proxyHost=proxy | https://localhost/ | ",
            "https.proxyHost=proxy http.nonProxyHosts=*.Example;ledger.* | https://build.example/ | ",
            "https.proxyHost=proxy http.nonProxyHosts=*.Example;ledger.* | https://ledger.test/ | ",
            "https.proxyHost=proxy http.nonProxyHosts=*.Example;ledger.* | https://127.0.0.1/ | ",
            "https.proxyHost=proxy http.nonProxyHosts=*.Example;ledger.* | https://build.test/ | proxy:443",
            "https.proxyHost=proxy http.nonProxyHosts= | https://localhost/ | proxy:443",
            "https.proxyHost=proxy https.proxyPort=65535 | https://ledger.example/ | proxy:65535",
            "https.proxyHost=proxy https.proxyPort=65536 | https://ledger.example/ | proxy:443",
            "https.proxyHost=proxy https.proxyPort=99999 proxyPort=3128 | https://ledger.example/ | proxy:3128",
            "https.proxyHost=proxy https.proxyPort=0 | https://ledger.example/ | proxy:443"})
    @DisplayName("the proxy properties of the caller choose the proxy of an address as Java does: by the scheme, else the one for all, with the port of the scheme when none is given or the number is no port, and never for this PC or a host of http.nonProxyHosts, whose empty value sends everything to the proxy")
    void theProxyIsTheOneOfTheCaller(String given, URI address, @Nullable String proxy) {
        Map<String, String> properties = Stream.of(given.split(" ")).map(property -> property.split("=", 2))
                .collect(Collectors.toMap(property -> property[0], property -> property[1].replace(';', '|')));
        HttpClient.Builder ofALibrary = HttpClient.newBuilder();

        HttpClient ofTheCall = clientDuring(properties, ofALibrary);

        try (HttpClient built = ofALibrary.build()) {
            for (HttpClient client : List.of(ofTheCall, built)) {
                Proxy chosen = client.proxy().orElseThrow().select(address).getFirst();
                assertThat(chosen == Proxy.NO_PROXY ? null : chosen.address().toString().replace("/<unresolved>", "")).isEqualTo(proxy);
            }
        }
    }

    /** The client of a command whose caller has given these properties; the builder is set up for it as well. */
    private HttpClient clientDuring(Map<String, String> properties, HttpClient.Builder ofALibrary) {
        AtomicReference<HttpClient> client = new AtomicReference<>(ofThisProcess);
        HttpConnections.during(with(properties), () -> {
            client.set(HttpConnections.client(ofThisProcess));
            HttpConnections.applyTo(ofALibrary);
        });
        return client.get();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8055")
    @Test
    @DisplayName("a command has a client of its own only while it runs and only when its caller has given a store or a proxy: a property whose name merely starts like one of a store gives none")
    void onlyWhatIsGivenChangesTheClientOfACommand() {
        HttpClient.Builder ofALibrary = HttpClient.newBuilder();

        assertThat(clientDuring(Map.of(), ofALibrary)).isSameAs(ofThisProcess);
        assertThat(clientDuring(Map.of("javax.net.ssl.trustStoreCustom", "abc", "javax.net.ssl.keyStoreFolder", "abc"), ofALibrary))
                .isSameAs(ofThisProcess);
        assertThat(clientDuring(Map.of("https.proxyHost", "proxy"), ofALibrary)).isNotSameAs(ofThisProcess);
        assertThat(HttpConnections.client(ofThisProcess)).as("the command is over").isSameAs(ofThisProcess);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7923")
    @Test
    @DisplayName("a store that cannot be used is a failure that names the store as it was given, its property and the kind of the failure, never its password")
    void aStoreThatCannotBeUsedIsNamedWithoutItsPassword() throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        try (OutputStream file = Files.newOutputStream(folder.resolve("private.p12"))) {
            store.store(file, "right".toCharArray());
        }
        CommandRequest request = with(Map.of("javax.net.ssl.trustStore", "private.p12", "javax.net.ssl.trustStorePassword", "wrong-password"));

        assertThatThrownBy(() -> HttpConnections.during(request, () -> {
            throw new AssertionError("the command does not run");
        })).isInstanceOfSatisfying(FailureException.class, failure -> {
            assertThat(failure.code()).isEqualTo(ClientErrorCode.KEY_STORE_INVALID);
            assertThat(failure.arguments()).containsExactly("private.p12", "javax.net.ssl.trustStore", "IOException");
        }).hasMessageNotContaining("wrong-password");
        assertThat(request).asString().doesNotContain("wrong-password");
    }
}
