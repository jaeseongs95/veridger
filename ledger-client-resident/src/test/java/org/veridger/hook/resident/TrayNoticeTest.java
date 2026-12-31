// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.AWTError;
import java.awt.AWTException;
import java.awt.HeadlessException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.ProductVersion;
import org.veridger.hookclient.OwnerOnlyFiles;
import org.veridger.hookclient.StateFolder;

/** The icon of the program, on a desktop of the test: what the program does while the desktop hangs or fails, and the text. */
@VeridgerKind("UNIT")
class TrayNoticeTest {

    /** Only bounds a program that hangs: far above what a start or an end takes on a busy machine. */
    private static final Duration HANGS = Duration.ofSeconds(30);

    private final List<AnnotationConfigApplicationContext> contexts = new ArrayList<>();

    @AfterEach
    void closeTheContexts() {
        contexts.forEach(AnnotationConfigApplicationContext::close);
    }

    private AnnotationConfigApplicationContext context(NotificationArea desktop) {
        AnnotationConfigApplicationContext context = ResidentTestBeans.context(desktop);
        contexts.add(context);
        return context;
    }

    private ResidentLife lifeOn(NotificationArea desktop) {
        return context(desktop).getBean(ResidentLife.class);
    }

    private static StateFolder state(Path home) {
        return StateFolder.locate(home.toString(), home.resolve("keys").toString());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7913")
    @Test
    @DisplayName("the clients can find the program before it asks the desktop for the icon, and it ends although the desktop never answers")
    void nothingWaitsForTheDesktop(@TempDir Path home) throws Exception {
        StateFolder state = state(home);
        CompletableFuture<Boolean> addressBeforeIcon = new CompletableFuture<>();
        CountDownLatch neverDuringTheTest = new CountDownLatch(1);
        ResidentLife life = lifeOn((_, _) -> {
            addressBeforeIcon.complete(Files.exists(state.addressFile()));
            try {
                neverDuringTheTest.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return true;
        });
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> running = pool.submit(() -> {
                life.run(state, "build-test", 1);
                return null;
            });
            try {
                assertThat(addressBeforeIcon.get(HANGS.toSeconds(), TimeUnit.SECONDS)).isTrue();
                life.end();
                assertThat(running).succeedsWithin(HANGS);
            } finally {
                neverDuringTheTest.countDown();
                life.end();
            }
        }
    }

    /** A desktop that cannot show the icon, by the way it says so. */
    private static Stream<Named<NotificationArea>> brokenDesktops() {
        return Stream.of(
                Named.of("the area takes no icon", (_, _) -> {
                    throw new AWTException("no icon can be added");
                }),
                Named.of("no screen", (_, _) -> {
                    throw new HeadlessException("no screen");
                }),
                Named.of("no toolkit", (_, _) -> {
                    throw new AWTError("no toolkit");
                }),
                Named.of("no library of the desktop", (_, _) -> {
                    throw new UnsatisfiedLinkError("no library of the desktop");
                }),
                Named.of("no area any more", (_, _) -> {
                    throw new UnsupportedOperationException("the area has gone since it was asked for");
                }));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7914")
    @ParameterizedTest
    @MethodSource("brokenDesktops")
    @DisplayName("a desktop that fails does not end the program: the clients still find it, and it ends when it is asked to")
    void aBrokenDesktopDoesNotEndTheProgram(NotificationArea broken, @TempDir Path home) throws Exception {
        StateFolder state = state(home);
        CompletableFuture<Thread> asked = new CompletableFuture<>();
        ResidentLife life = lifeOn((text, warning) -> {
            asked.complete(Thread.currentThread());
            return broken.show(text, warning);
        });
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> running = pool.submit(() -> {
                life.run(state, "build-test", 1);
                return null;
            });
            try {
                assertThat(asked.get(HANGS.toSeconds(), TimeUnit.SECONDS).join(HANGS)).as("the failure is over").isTrue();
                assertThat(running).isNotDone();
                assertThat(state.addressFile()).exists();
                life.end();
                assertThat(running).succeedsWithin(HANGS);
            } finally {
                life.end();
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8060")
    @Test
    @DisplayName("an error of the program itself is not taken for a desktop that fails: it is not hidden")
    void anErrorOfTheProgramIsNotHidden() throws Exception {
        CompletableFuture<Throwable> notHidden = new CompletableFuture<>();
        NoClassDefFoundError damaged = new NoClassDefFoundError("a class of the program is missing");
        TrayNotice notice = context((_, _) -> {
            Thread.currentThread().setUncaughtExceptionHandler((_, error) -> notHidden.complete(error));
            throw damaged;
        }).getBean(TrayNotice.class);

        notice.show(false);

        assertThat(notHidden.get(HANGS.toSeconds(), TimeUnit.SECONDS)).isSameAs(damaged);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7939")
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("the user is told to run connect again when the saved connection of the agents cannot be used, and is told nothing when there is none")
    void theUserIsToldThatTheAgentsAreCutOff(boolean savedAndUnusable, @TempDir Path home) throws Exception {
        StateFolder state = state(home);
        if (savedAndUnusable) {
            OwnerOnlyFiles files = OwnerOnlyFiles.forFolder(state.directory(), new ResidentAccountProperties("").userName());
            files.createDirectories(state.directory());
            files.writeNew(state.connectionFile(), "no connection".getBytes(StandardCharsets.UTF_8));
        }
        CompletableFuture<Optional<String>> told = new CompletableFuture<>();
        ResidentLife life = lifeOn((_, warning) -> told.complete(Optional.ofNullable(warning)));
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> running = pool.submit(() -> {
                life.run(state, "build-test", 1);
                return null;
            });
            try {
                Optional<String> warning = told.get(HANGS.toSeconds(), TimeUnit.SECONDS);
                if (savedAndUnusable) {
                    assertThat(warning).hasValueSatisfying(text -> assertThat(text).contains("connect", "resident.log"));
                } else {
                    assertThat(warning).isEmpty();
                }
            } finally {
                life.end();
            }
            assertThat(running).succeedsWithin(HANGS);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7915")
    @Test
    @DisplayName("the icon says the name and the version of the program in Korean to a user of Korean and in English to every other user")
    void theTextFollowsTheLanguageOfTheUser() {
        String version = ProductVersion.current().text();
        String english = "Veridger client " + version + " is running";
        assertThat(TrayNotice.text(Locale.KOREA)).isEqualTo("Veridger 클라이언트 " + version + " 실행 중");
        assertThat(TrayNotice.text(Locale.US)).isEqualTo(english);
        assertThat(TrayNotice.text(Locale.FRANCE)).isEqualTo(english);
    }
}
