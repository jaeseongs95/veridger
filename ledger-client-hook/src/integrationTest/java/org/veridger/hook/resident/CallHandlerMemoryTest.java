// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.HookBeans;
import org.veridger.hookclient.HookAnswer;
import org.veridger.hookclient.HookCall;
import org.veridger.hookclient.ResidentAddress;
import org.veridger.hookclient.ResidentClient;
import org.veridger.hookclient.Wire;

/** {@link CallHandler} admits a call by the memory it declares, over loopback HTTP, and reads the declared length strictly. */
@VeridgerKind("INT")
class CallHandlerMemoryTest {

    private static final long MIB = 1024L * 1024L;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9800")
    @Test
    @DisplayName("the declared length is read only as a plain decimal number: a sign, a blank inside or other text is no length")
    void theDeclaredLengthIsAPlainNumber() {
        assertThat(CallHandler.declaredLength("42")).isEqualTo(42);
        assertThat(CallHandler.declaredLength(" 042 ")).isEqualTo(42);
        assertThat(CallHandler.declaredLength("+42")).isEqualTo(-1);
        assertThat(CallHandler.declaredLength("-1")).isEqualTo(-1);
        assertThat(CallHandler.declaredLength("4 2")).isEqualTo(-1);
        assertThat(CallHandler.declaredLength("")).isEqualTo(-1);
        assertThat(CallHandler.declaredLength("abc")).isEqualTo(-1);
        assertThat(CallHandler.declaredLength("9".repeat(18))).isEqualTo(999_999_999_999_999_999L);
        assertThat(CallHandler.declaredLength("9".repeat(30))).isEqualTo(Long.MAX_VALUE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9801")
    @Test
    @DisplayName("a call whose share is not free within the wait is answered as busy (exit 2, a message) without its body being read, and is answered when the share is free")
    void aCallBeyondTheBudgetIsAnsweredAsBusy() throws Exception {
        CallMemory memory = new CallMemory(4 * MIB);
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/call", new CallHandler(new HookService(HookBeans.cli()), new Wire(), memory,
                Duration.ofMillis(200)));
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            server.setExecutor(executor);
            server.start();
            try {
                ResidentAddress address = new ResidentAddress(server.getAddress().getPort(), ProcessHandle.current().pid(), 0L, "b",
                        "s".repeat(43));
                ResidentClient client = new ResidentClient(new Wire(), 10_000);
                assertThat(memory.enter(memory.total(), Duration.ZERO)).isTrue();

                HookAnswer busy = client.call(address, new HookCall(List.of(), new byte[0]));
                assertThat(busy.exit()).isEqualTo(2);
                assertThat(StandardCharsets.UTF_8.decode(ByteBuffer.wrap(busy.stderr())).toString()).contains("busy with other large calls");

                memory.leave(memory.total());
                HookAnswer answered = client.call(address, new HookCall(List.of(), new byte[0]));
                assertThat(StandardCharsets.UTF_8.decode(ByteBuffer.wrap(answered.stderr())).toString()).contains("usage:");
                // the handler gives the share back after it has sent the answer, so the client can read the answer first: the share
                // is back within a moment (a next call waits for it the same way, up to its wait)
                assertThat(memory.enter(memory.total(), Duration.ofSeconds(5))).as("the answered call gave its share back").isTrue();
            } finally {
                server.stop(0);
            }
        }
    }
}
