// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.support.StaticApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.ProcessAccount;
import org.veridger.hook.HookExitCode;
import org.veridger.hookclient.AddressFile;
import org.veridger.hookclient.StateFolder;
import org.veridger.testing.Waits;

/** Command-line usage, error-handling, and interruption tests for {@link ResidentRunner}. */
@VeridgerKind("UNIT")
class ResidentRunnerTest {

    private static final Duration HANGS = Duration.ofSeconds(30);

    /** A runner without a web server: the port that it publishes is one that nothing answers on. */
    private final List<AnnotationConfigApplicationContext> contexts = new ArrayList<>();

    @AfterEach
    void closeTheContexts() {
        contexts.forEach(AnnotationConfigApplicationContext::close);
    }

    private AnnotationConfigApplicationContext context() {
        AnnotationConfigApplicationContext context = ResidentTestBeans.context((_, _) -> false);
        contexts.add(context);
        return context;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1870")
    @Test
    @DisplayName("ResidentRunner records exit code 2 on missing arguments, wrong count, or wrong command word")
    void recordsExitTwoOnUsageErrors(@TempDir Path dir) {

        AnnotationConfigApplicationContext emptyArgsContext = context();
        HookExitCode emptyArgs = emptyArgsContext.getBean(HookExitCode.class);
        emptyArgsContext.getBean(ResidentRunner.class).run(new DefaultApplicationArguments());
        assertThat(emptyArgs.getExitCode()).isEqualTo(2);

        AnnotationConfigApplicationContext tooFewContext = context();
        HookExitCode tooFew = tooFewContext.getBean(HookExitCode.class);
        tooFewContext.getBean(ResidentRunner.class).run(new DefaultApplicationArguments("start", dir.toString()));
        assertThat(tooFew.getExitCode()).isEqualTo(2);

        AnnotationConfigApplicationContext wrongWordContext = context();
        HookExitCode wrongWord = wrongWordContext.getBean(HookExitCode.class);
        wrongWordContext.getBean(ResidentRunner.class).run(new DefaultApplicationArguments("stop", dir.toString(), "build-1"));
        assertThat(wrongWord.getExitCode()).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1872")
    @Test
    @DisplayName("ResidentRunner records exit code 2 when state folder path is invalid or blocked by a regular file")
    void recordsExitTwoOnInvalidPathAndIoFailure(@TempDir Path dir) throws IOException {

        AnnotationConfigApplicationContext invalidPathContext = context();
        HookExitCode invalidPath = invalidPathContext.getBean(HookExitCode.class);
        invalidPathContext.getBean(ResidentRunner.class).run(new DefaultApplicationArguments("start", "\0bad-path", "build-1"));
        assertThat(invalidPath.getExitCode()).isEqualTo(2);

        Path blockingFile = Files.writeString(dir.resolve("state-file"), "x", StandardCharsets.UTF_8);
        AnnotationConfigApplicationContext ioFailureContext = context();
        HookExitCode ioFailure = ioFailureContext.getBean(HookExitCode.class);
        ioFailureContext.getBean(ResidentRunner.class).run(new DefaultApplicationArguments("start", blockingFile.toString(), "build-1"));
        assertThat(ioFailure.getExitCode()).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1869")
    @Test
    @DisplayName("ResidentRunner preserves the interrupt flag and records exit code 2 when interrupted while serving")
    void preservesInterruptFlagAndRecordsExitTwoWhenInterrupted(@TempDir Path home) throws Exception {
        StateFolder state = StateFolder.locate(home.toString(), home.resolve("keys").toString());
        AnnotationConfigApplicationContext context = context();
        HookExitCode exitCode = context.getBean(HookExitCode.class);
        ResidentRunner runner = context.getBean(ResidentRunner.class);
        AtomicBoolean interruptedAfterRun = new AtomicBoolean();

        Thread worker = new Thread(() -> {
            runner.run(new DefaultApplicationArguments(
                    ResidentRunner.START, state.directory().toString(), "build-interrupt"));
            interruptedAfterRun.set(Thread.currentThread().isInterrupted());
        }, "resident-runner-interrupt-test");
        worker.start();
        try {
            AddressFile address = AddressFile.of(state.addressFile());
            Waits.untilOrFail("the resident address file", HANGS, () -> !worker.isAlive() || address.read().isPresent());
            assertThat(address.read()).as("the address of the running program").isPresent();
            worker.interrupt();
            worker.join(HANGS);

            assertThat(worker.isAlive()).isFalse();
            assertThat(interruptedAfterRun).isTrue();
            assertThat(exitCode.getExitCode()).isEqualTo(2);
            assertThat(state.addressFile()).doesNotExist();
        } finally {
            worker.interrupt();
            worker.join(2_000L);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8059")
    @Test
    @DisplayName("when the application closes, the address file has gone before the web server stops, and the life ends without a failure")
    void theAddressIsWithdrawnWhenTheApplicationCloses(@TempDir Path home) throws Exception {
        StateFolder state = StateFolder.locate(home.toString(), home.resolve("keys").toString());
        AnnotationConfigApplicationContext context = context();
        ResidentLife life = context.getBean(ResidentLife.class);
        HookExitCode exitCode = context.getBean(HookExitCode.class);
        ResidentRunner runner = context.getBean(ResidentRunner.class);
        Thread program = new Thread(() -> runner.run(new DefaultApplicationArguments(
                ResidentRunner.START, state.directory().toString(), "build-close")), "resident-runner-close-test");
        program.start();
        try {
            AddressFile address = AddressFile.of(state.addressFile());
            Waits.untilOrFail("the resident address file", HANGS, () -> !program.isAlive() || address.read().isPresent());
            assertThat(address.read()).as("the address of the running program").isPresent();

            life.onApplicationEvent(new ContextClosedEvent(new StaticApplicationContext()));

            assertThat(state.addressFile()).as("when the listeners of the end have run, and before the web server stops").doesNotExist();
            program.join(HANGS);
            assertThat(program.isAlive()).isFalse();
            assertThat(exitCode.getExitCode()).isZero();
        } finally {
            program.interrupt();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1873")
    @Test
    @DisplayName("ResidentAccountProperties returns explicit user name or falls back to process account when null or blank")
    void residentAccountPropertiesResolvesExplicitAndFallbackUserNames() {
        String expectedFallback = ProcessAccount.name().orElse("");
        assertThat(new ResidentAccountProperties("custom-owner").userName()).isEqualTo("custom-owner");
        assertThat(new ResidentAccountProperties(null).userName()).isEqualTo(expectedFallback);
        assertThat(new ResidentAccountProperties("   ").userName()).isEqualTo(expectedFallback);
    }
}
