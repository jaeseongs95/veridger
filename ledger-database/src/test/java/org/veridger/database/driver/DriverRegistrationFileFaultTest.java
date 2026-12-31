// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.driver.DriverRegistrationFile.Location;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.testing.DirectoryLinks;
import org.veridger.testing.files.FaultFileSystem;
import org.veridger.testing.files.FaultFileSystem.Operation;

/** The registration file when its folder fails it, or when another account may write into that folder. */
@VeridgerKind("UNIT")
class DriverRegistrationFileFaultTest {

    private static final String NAME = "jdbc-driver.yaml";
    private static final DriverRegistration OLD = registration("a");
    private static final DriverRegistration NEW = registration("b");

    @TempDir
    Path temp;

    private Path folder;

    private static DriverRegistration registration(String digit) {
        return new DriverRegistration(Path.of("/drivers/" + digit + ".jar"), "org.example.Driver", digit.repeat(64),
                Instant.parse("2026-11-05T10:00:00Z"));
    }

    @BeforeEach
    void registerTheOldDriver() {
        folder = temp.resolve("conf");
        in(folder).write(OLD);
    }

    private static DriverRegistrationFile in(Path folder) {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(Location.class, () -> new Location(folder.resolve(NAME)));
            context.register(RegistrationYaml.class, DriverRegistrationFile.class);
            context.refresh();
            return context.getBean(DriverRegistrationFile.class);
        }
    }

    private void assertRegistered(DriverRegistration expected) throws IOException {
        assertThat(in(folder).read().orElseThrow().sha256()).isEqualTo(expected.sha256());
        try (Stream<Path> files = Files.list(folder)) {
            assertThat(files.map(file -> file.getFileName().toString())).containsExactly(NAME);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7560")
    @Test
    @DisplayName("a file of another account that takes the path of the new file before it is written does not get its content")
    void theContentNeverGoesToAnotherFile() throws IOException {
        Path foreign = Files.writeString(temp.resolve("foreign"), "of another account");
        Predicate<Path> secondOpen = FaultFileSystem.nth(2, path -> path.toString().endsWith(".tmp"));
        FaultFileSystem swapping = new FaultFileSystem(FileSystems.getDefault()).failing(Operation.WRITE, path -> {
            if (secondOpen.test(path)) {
                standIn(path, foreign);
            }
            return false;
        });

        in(swapping.wrap(folder)).write(NEW);

        assertThat(foreign).hasContent("of another account");
        assertRegistered(NEW);
    }

    private static void standIn(Path path, Path foreign) {
        try {
            Files.delete(path);
            Files.createLink(path, foreign);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7561")
    @Test
    @DisplayName("a file of another account that takes the path of the new file before it is moved does not become the registration")
    void anotherFileIsNeverTheRegistration() throws IOException {
        FaultFileSystem swapping = new FaultFileSystem(FileSystems.getDefault()).swapsBeforeMove("of another account");

        Throwable refused = catchThrowable(() -> in(swapping.wrap(folder)).write(NEW));

        if (refused == null) {
            assertRegistered(NEW);
        } else {
            // a host that cannot keep the other file out sees it, and leaves the registration as it was
            assertThat(refused).hasStackTraceContaining("changed while it was written");
            assertThat(in(folder).read().orElseThrow().sha256()).isEqualTo(OLD.sha256());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7562")
    @Test
    @DisplayName("a new file that cannot be written fails before the audit row, and the registration stays as it was")
    void anUnwrittenFileFailsBeforeTheAuditRow() throws IOException {
        // a folder that cannot be looked at cannot be written into on any host
        FaultFileSystem failing = new FaultFileSystem(FileSystems.getDefault()).failing(Operation.READ_ATTRIBUTES,
                path -> path.endsWith("conf"));
        AtomicBoolean audited = new AtomicBoolean();

        assertThatThrownBy(() -> in(failing.wrap(folder)).register(NEW, () -> audited.set(true)))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.INTERNAL_ERROR));

        assertThat(audited).isFalse();
        assertRegistered(OLD);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8064")
    @ParameterizedTest
    @ValueSource(strings = {"", "# nothing but a comment\n", "ledger:\n", "ledger:\n  jdbc:\n", "ledger:\n  jdbc:\n    driver:\n",
            "ledger:\n  jdbc:\n    driver:\n      jar: /drivers/a.jar\n      class-name: org.example.Driver\n",
            "ledger: [", "just a text"})
    @DisplayName("a registration file that names no complete driver, or is no YAML of one, is DRIVER_INVALID naming the file")
    void aFileThatIsNoRegistrationIsRefused(String content) throws IOException {
        Files.writeString(folder.resolve(NAME), content);

        assertThatThrownBy(() -> in(folder).read()).isInstanceOfSatisfying(InfrastructureException.class, failure -> {
            assertThat(failure.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
            assertThat(failure.args()).singleElement().asString().contains(folder.resolve(NAME).toString());
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8726")
    @Test
    @DisplayName("the refusal of a registration file that is no YAML carries no text of the file")
    void theRefusalShowsNothingOfTheFile() throws IOException {
        Files.writeString(folder.resolve(NAME), "ledger:\n  note: Sup3rSecretValue: broken\n");

        assertThatThrownBy(() -> in(folder).read()).isInstanceOf(InfrastructureException.class)
                .satisfies(failure -> assertThat(stackTraceOf(failure)).doesNotContain("Sup3rSecretValue"));
    }

    private static String stackTraceOf(Throwable failure) {
        StringWriter text = new StringWriter();
        failure.printStackTrace(new PrintWriter(text));
        return text.toString();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7563")
    @Test
    @DisplayName("a folder of the registration that is reached through a link is used, as the configuration import uses it")
    void aLinkedFolderIsUsed() throws IOException {
        Path link = temp.resolve("linked-conf");
        DirectoryLinks.createDirectoryLink(link, folder);
        try {
            in(link).write(NEW);

            assertRegistered(NEW);
        } finally {
            Files.deleteIfExists(link);
        }
    }
}
