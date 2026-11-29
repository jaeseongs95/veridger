// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.time.Duration;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.cli.seed.InstallDefaults;
import org.veridger.cli.seed.PackagedSeed;

/**
 * The ticket and the bytes of a file leave the machine over https only; plain http is for a loopback host, and nothing
 * allows more.
 */
class TransferEndpointTest {

    private final TransferEndpoint endpoint = new TransferEndpoint(new InstallDefaults(new PackagedSeed()));

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:8765", "http://LOCALHOST", "http://127.0.0.1:8765/mcp",
            "http://127.1.2.3", "http://[::1]:8765", "http://[0:0:0:0:0:0:0:1]", "http://[::ffff:127.0.0.1]", "https://example.test",
            "https://example.test:8443/mcp", "HTTPS://Example.Test", "https://127.0.0.1:9", "https://10.0.0.5"})
    void loopbackMayUsePlainHttpAndEveryHostMayUseHttps(String url) {
        URI resolved = endpoint.resolve(url);
        assertThat(resolved.getPath()).isEmpty();
        assertThat(resolved.getScheme()).isIn("http", "https");
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://example.test", "http://example.test:8765/mcp", "http://10.0.0.5", "http://192.168.1.2:8765",
            "http://[2001:db8::1]", "http://[::ffff:10.0.0.5]", "http://[...]", "http://[1.2.3.4]", "http://localhost.example.test", "http://127.0.0.1.example.test", "http://0.0.0.0",
            "http://256.1.1.1", "ftp://127.0.0.1", "127.0.0.1:8765", "http:///nohost", "http://user:secret@127.0.0.1",
            "http://127.0.0.1?x=1", "http://127.0.0.1#fragment"})
    void everyOtherPlainHttpAddressAndEveryUnusableOneIsRefused(String url) {
        assertThatThrownBy(() -> endpoint.resolve(url)).isInstanceOfSatisfying(UsageException.class,
                refused -> assertThat(refused.code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE));
    }

    @Test
    void withoutAnAddressTheLocalServerAtTheInstalledPortIsUsed() {
        URI local = endpoint.resolve(null);
        assertThat(local.getScheme()).isEqualTo("http");
        assertThat(local.getHost()).isEqualTo("127.0.0.1");
        assertThat(local.getPort()).isPositive();
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "0.0.0.0", "256.1.1.1", "1.2.3.4", "::1", "0:0:0:0:0:0:0:1", "2001:db8::1", "::", ":",
            "::ffff:127.0.0.1", "1:2:3:4:5:6:1.2.3.4", "FE80::ABCD", "a:", ":.", "1.2.3.4:", "1.:", ":1.2.3.4.5.6"})
    void aDottedQuadOrAHexAndColonTextIsALiteral(String name) {
        assertThat(TransferEndpoint.isLiteral(name)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ".", "...", "....", "1.2.3", "1.2.3.4.5", "1..2.3", ".1.2.3", "1.2.3.", "1234.1.1.1", "a.b.c.d",
            "localhost", "example.test", "127.0.0.1.example.test", "12345", "abcdef", "::g", "::1%eth0", "::1 ",
            "١.٢.٣.٤"})
    void anythingElseIsNotALiteral(String name) {
        assertThat(TransferEndpoint.isLiteral(name)).isFalse();
    }

    @Test
    void aLongColonOrDotTextIsJudgedInLinearTime() {
        String colons = ":".repeat(200_000);
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            assertThat(TransferEndpoint.isLiteral(colons)).isTrue();
            assertThat(TransferEndpoint.isLiteral(colons + "x")).isFalse();
            assertThat(TransferEndpoint.isLiteral("a".repeat(200_000) + "g")).isFalse();
            assertThat(TransferEndpoint.isLiteral(".".repeat(200_000))).isFalse();
            assertThat(TransferEndpoint.isLiteral("1.".repeat(200_000))).isFalse();
        });
    }
}
