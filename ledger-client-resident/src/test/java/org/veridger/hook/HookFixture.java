// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.veridger.hook.keys.HostKeyStore;
import tools.jackson.databind.JsonNode;

/**
 * Per-test fixture: runs the hook in process with the test's own key folder and a fixed clock ({@link #NOW}, moved
 * with {@link #at}). The signed attestation of a run is checked with {@link #stamp}: parsed, claims compared, signature
 * verified with the public key of the host key of the key folder.
 */
@RequiredArgsConstructor
final class HookFixture {

    /** The host session id used by the tests; it exercises the whole allowed character set. */
    static final String HOST_ID = "parent-1234_ab.cd";

    /** The time of the injected clock until a test moves it. */
    static final Instant NOW = Instant.parse("2026-11-11T09:00:00Z");

    private final JsonCodec codec = HookContext.bean(JsonCodec.class);
    private final HostDialects dialects = HookContext.bean(HostDialects.class);
    /** The key folder of this test (not created until the first key). */
    @Getter(AccessLevel.PACKAGE)
    private final Path keyDirectory;
    private Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    /** Moves the injected clock; the next run issues its attestation at this time. */
    HookFixture at(Instant instant) {
        this.clock = Clock.fixed(instant, ZoneOffset.UTC);
        return this;
    }

    Run run(String[] args, byte[] stdin) {
        return run(args, new ByteArrayInputStream(stdin));
    }

    Run run(String[] args, InputStream stdin) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        // a new store and a new command for every run: like a new process, nothing is kept between two runs. The codec and the
        // dialects are the stateless beans of the shared context; the store and the clock are this test's own.
        HostKeyStore store = TestStores.open(keyDirectory);
        Clock now = clock;
        HookCli cli;
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(JsonCodec.class, () -> codec);
            context.registerBean(HostDialects.class, () -> dialects);
            context.registerBean(Clock.class, () -> now);
            context.registerBean(HostKeyStore.class, () -> store);
            context.register(LedgerHook.class, HookCli.class);
            context.refresh();
            cli = context.getBean(HookCli.class);
        }
        int exit = cli.run(args, stdin, out, err);
        return new Run(exit, out.toByteArray(), err.toByteArray());
    }

    Run run(HostScenario host, byte[] stdin) {
        return run(new String[] {host.client().argument()}, stdin);
    }

    /** Runs the hook and requires the clean channels of HK-016: exit 0, nothing on stderr. */
    Run runClean(HostScenario host, byte[] stdin) {
        Run run = run(host, stdin);
        assertThat(run.err()).as("stderr").isEmpty();
        assertThat(run.exit()).as("exit code").isZero();
        return run;
    }

    /** Checks the attestation of a direct call of the standard host id that was answered by {@code run}. */
    Attestations.Stamp stamp(HostScenario host, String op, JsonNode sent, Run run) {
        return stamp(host, HOST_ID, op, sent, run);
    }

    Attestations.Stamp stamp(HostScenario host, String hostId, String op, JsonNode sent, Run run) {
        return stampCarrier(host.server(), host.author(hostId), op, sent, host.stampedPart(run));
    }

    /**
     * Checks the attestation inside {@code carrier}: the stamped arguments of a call to the MCP server {@code server}
     * whose own arguments were {@code sent}.
     */
    Attestations.Stamp stampCarrier(String server, String author, String op, JsonNode sent, JsonNode carrier) {
        return Attestations.verify(keyDirectory, Attestations.Window.at(clock.instant()), server, author, op, sent,
                carrier);
    }
}
