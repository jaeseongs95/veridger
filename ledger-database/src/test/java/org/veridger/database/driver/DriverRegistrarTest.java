// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.fake.FakeDriverA;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.DirectoryLinks;
import org.veridger.testing.OwnerOnlyFiles;

/** Boundary tests for {@link DriverRegistrar} pre-I/O path validation and symlink/junction checks. */
@VeridgerKind("UNIT")
class DriverRegistrarTest {

    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");
    private static final String FAKE_CLASS = FakeDriverA.class.getName();
    private static final String JDBC_URL = "jdbc:fake:test";

    private static Path createDriverJar(Path target) throws IOException {
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(target))) {
            for (Class<?> type : List.of(org.veridger.database.fake.BaseFakeDriver.class, FakeDriverA.class)) {
                String entry = type.getName().replace('.', '/') + ".class";
                jar.putNextEntry(new JarEntry(entry));
                try (var in = DriverRegistrarTest.class.getClassLoader().getResourceAsStream(entry)) {
                    assertThat(in).isNotNull();
                    jar.write(in.readAllBytes());
                }
                jar.closeEntry();
            }
        }
        OwnerOnlyFiles.restrict(target);
        return target;
    }

    static Stream<String> uncAndDeviceInputs() {
        return Stream.of(
                "\\\\192.0.2.1\\share\\driver.jar",
                "//192.0.2.1/share/driver.jar",
                "\\/192.0.2.1/share/driver.jar",
                "/\\192.0.2.1/share/driver.jar",
                "\\\\.\\NUL",
                "\\\\?\\C:\\drivers\\driver.jar",
                "relative/driver.jar",
                "x",
                "bad\0driver.jar");
    }

    /** The registrar as a container assembles it with this stand-in for the loader. */
    private static DriverRegistrar registrar(DriverLoader loader, String url, Path allowed) {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getBeanFactory().registerSingleton("loader", loader);
            context.registerBean(DriverRegistrar.class, url, allowed);
            context.refresh();
            return context.getBean(DriverRegistrar.class);
        }
    }

    /** The registrar as a container assembles it with the product's loader, for this URL and this directory. */
    private static DriverRegistrar registrar(String url, Path allowed) {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(DriverLoader.class);
            context.registerBean(DriverRegistrar.class, url, allowed);
            context.refresh();
            return context.getBean(DriverRegistrar.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6520")
    @ParameterizedTest
    @MethodSource("uncAndDeviceInputs")
    @DisplayName("UNC, mixed-slash UNC, device paths, relative paths, and NUL bytes are refused before filesystem I/O")
    void uncMixedSlashAndDevicePathsAreRefusedBeforeIo(String candidate) {
        // any look at the file system would begin with the real path of the allowed directory
        Path allowed = mock(Path.class);
        DriverLoader loader = mock(DriverLoader.class);
        DriverRegistrar registrar = registrar(loader, JDBC_URL, allowed);

        InfrastructureException ex = catchThrowableOfType(InfrastructureException.class,
                () -> registrar.check(candidate, FAKE_CLASS, NOW));

        verifyNoInteractions(allowed, loader);
        assertThat(ex).isNotNull();
        assertThat(ex.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
        assertThat(ex.args()).containsExactly(DriverRegistrar.REFUSED_REASON);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6521")
    @Test
    @DisplayName("Reserved Windows device names, traversal, placeholders, and sibling prefixes are refused syntactically")
    void reservedNamesTraversalAndSiblingPrefixRefused(@TempDir Path dir) throws IOException {
        Path allowed = Files.createDirectories(dir.resolve("allowed"));
        Path sibling = Files.createDirectories(dir.resolve("allowed-evil"));
        Path evilJar = createDriverJar(sibling.resolve("driver.jar"));
        // no file system is asked for these: the allowed directory itself is not looked at
        Path untouched = mock(Path.class);
        DriverRegistrar syntactic = registrar(mock(DriverLoader.class), JDBC_URL, untouched);
        for (String candidate : List.of(
                allowed.resolve("NUL").toString(),
                allowed.resolve("CON.jar").toString(),
                allowed.resolve("CON .jar").toString(),
                allowed.resolve("NUL .jar").toString(),
                allowed.resolve("COM1 .jar").toString(),
                allowed.resolve("LPT9   .jar").toString(),
                allowed + "/" + "CON   ",
                allowed + "/" + "CON.",
                allowed + "/CON/../driver.jar",
                allowed.resolve("${user.home}/driver.jar").toString())) {
            assertRefused(syntactic, candidate);
            verifyNoInteractions(untouched);
        }
        // a host that refuses such a name in a path never comes to the check of the name, so it is asked directly
        for (String trailingBareDevice : List.of("CON   ", "CON.")) {
            assertThat(DriverRegistrar.containsReservedDeviceName(syntheticSingleSegmentPath(trailingBareDevice)))
                    .as(trailingBareDevice).isTrue();
        }

        // a jar that would load, outside the allowed directory
        DriverRegistrar registrar = registrar(JDBC_URL, allowed);
        assertRefused(registrar, allowed.resolve("../allowed-evil/driver.jar").toString());
        assertRefused(registrar, evilJar.toString());
    }

    private static void assertRefused(DriverRegistrar registrar, String candidate) {
        InfrastructureException ex = catchThrowableOfType(InfrastructureException.class,
                () -> registrar.check(candidate, FAKE_CLASS, NOW));
        assertThat(ex).as(candidate).isNotNull();
        assertThat(ex.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
        assertThat(ex.args()).containsExactly(DriverRegistrar.REFUSED_REASON);
    }

    private static Path syntheticSingleSegmentPath(String segmentName) {
        return syntheticPath(segmentName, List.of(syntheticPath(segmentName, List.of())));
    }

    /** A path that shows {@code text} and iterates over {@code segments}, also where the host's file system refuses such a name. */
    private static Path syntheticPath(String text, List<Path> segments) {
        Path path = mock(Path.class);
        when(path.iterator()).thenAnswer(_ -> segments.iterator());
        when(path.toString()).thenReturn(text);
        return path;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6522")
    @Test
    @DisplayName("Symlink or NTFS junction inside allowed directory pointing outside is still rejected after syntactic pre-check")
    void symlinkOrJunctionEscapeIsRejected(@TempDir Path dir) throws Exception {
        Path allowed = Files.createDirectories(dir.resolve("allowed"));
        OwnerOnlyFiles.restrict(allowed);
        Path outside = Files.createDirectories(dir.resolve("outside"));
        createDriverJar(outside.resolve("escape.jar"));

        Path linkDir = allowed.resolve("linked");
        DirectoryLinks.createDirectoryLink(linkDir, outside);

        DriverRegistrar registrar = registrar(JDBC_URL, allowed);
        InfrastructureException ex = catchThrowableOfType(InfrastructureException.class,
                () -> registrar.check(linkDir.resolve("escape.jar").toString(), FAKE_CLASS, NOW));
        assertThat(ex).isNotNull();
        assertThat(ex.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
        assertThat(ex.args()).containsExactly(DriverRegistrar.REFUSED_REASON);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6523")
    @Test
    @DisplayName("Valid driver jar strictly inside allowed directory passes pre-checks and delegates to DriverLoader")
    void validJarInsideAllowedDirectorySucceeds(@TempDir Path dir) throws IOException {
        Path allowed = Files.createDirectories(dir.resolve("allowed"));
        OwnerOnlyFiles.restrict(allowed);
        Path jar = createDriverJar(allowed.resolve("driver.jar"));

        DriverRegistrar registrar = registrar(JDBC_URL, allowed);
        DriverRegistration registration = registrar.check(jar.toString(), FAKE_CLASS, NOW);

        assertThat(registration.className()).isEqualTo(FAKE_CLASS);
        assertThat(registration.jar()).isEqualTo(jar.toRealPath());
        assertThat(registration.sha256()).isEqualTo(Sha256.ofBytes(Files.readAllBytes(jar)).hex());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6524")
    @Test
    @DisplayName("Valid driver jar referenced through a linked allowed directory passes syntactic pre-check and resolves real path")
    void validJarInsideLinkedAllowedDirectorySucceeds(@TempDir Path dir) throws Exception {
        Path realAllowed = Files.createDirectories(dir.resolve("real-allowed"));
        OwnerOnlyFiles.restrict(realAllowed);
        Path jar = createDriverJar(realAllowed.resolve("driver.jar"));

        Path linkedAllowed = dir.resolve("linked-allowed");
        DirectoryLinks.createDirectoryLink(linkedAllowed, realAllowed);

        DriverRegistrar registrar = registrar(JDBC_URL, linkedAllowed);
        DriverRegistration registration = registrar.check(linkedAllowed.resolve("driver.jar").toString(),
                FAKE_CLASS, NOW);

        assertThat(registration.className()).isEqualTo(FAKE_CLASS);
        assertThat(registration.jar()).isEqualTo(jar.toRealPath());
        assertThat(registration.sha256()).isEqualTo(Sha256.ofBytes(Files.readAllBytes(jar)).hex());
    }
}
