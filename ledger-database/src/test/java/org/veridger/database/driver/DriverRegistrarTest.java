// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.database.fake.FakeDriverA;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.OwnerOnlyFiles;

/** Boundary tests for {@link DriverRegistrar} pre-I/O path validation and symlink/junction checks. */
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

    @ParameterizedTest
    @MethodSource("uncAndDeviceInputs")
    @DisplayName("UNC, mixed-slash UNC, device paths, relative paths, and NUL bytes are refused rapidly before filesystem I/O")
    void uncMixedSlashAndDevicePathsAreRefusedBeforeIo(String candidate, @TempDir Path dir) throws IOException {
        Path allowed = Files.createDirectories(dir.resolve("allowed"));
        DriverRegistrar registrar = new DriverRegistrar(null, JDBC_URL, allowed);

        Instant start = Instant.now();
        InfrastructureException ex = catchThrowableOfType(InfrastructureException.class,
                () -> registrar.check(candidate, FAKE_CLASS, NOW));

        assertThat(Duration.between(start, Instant.now())).isLessThan(Duration.ofSeconds(2));
        assertThat(ex).isNotNull();
        assertThat(ex.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
        assertThat(ex.args()).containsExactly(DriverRegistrar.REFUSED_REASON);
    }

    @Test
    @DisplayName("Reserved Windows device names, traversal, placeholders, and sibling prefixes are refused syntactically")
    void reservedNamesTraversalAndSiblingPrefixRefused(@TempDir Path dir) throws IOException {
        Path allowed = Files.createDirectories(dir.resolve("allowed"));
        Path sibling = Files.createDirectories(dir.resolve("allowed-evil"));
        Path evilJar = createDriverJar(sibling.resolve("driver.jar"));
        DriverRegistrar registrar = new DriverRegistrar(new DriverLoader(), JDBC_URL, allowed);

        List<String> rejected = List.of(
                allowed.resolve("NUL").toString(),
                allowed.resolve("CON.jar").toString(),
                allowed.resolve("CON .jar").toString(),
                allowed.resolve("NUL .jar").toString(),
                allowed.resolve("COM1 .jar").toString(),
                allowed.resolve("LPT9   .jar").toString(),
                allowed + "/" + "CON   ",
                allowed + "/" + "CON.",
                allowed.resolve("${user.home}/driver.jar").toString(),
                allowed.resolve("../allowed-evil/driver.jar").toString(),
                evilJar.toString());
        for (String candidate : rejected) {
            InfrastructureException ex = catchThrowableOfType(InfrastructureException.class,
                    () -> registrar.check(candidate, FAKE_CLASS, NOW));
            assertThat(ex).as(candidate).isNotNull();
            assertThat(ex.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
            assertThat(ex.args()).containsExactly(DriverRegistrar.REFUSED_REASON);
        }

        DriverRegistrar nullLoaderRegistrar = new DriverRegistrar(null, JDBC_URL, allowed);
        for (String paddedDevice : List.of("CON .jar", "NUL .jar", "COM1 .jar", "LPT9   .jar")) {
            Path resolved = allowed.resolve(paddedDevice).normalize();
            assertThat(DriverRegistrar.containsReservedDeviceName(resolved)).as(paddedDevice).isTrue();
            InfrastructureException ex = catchThrowableOfType(InfrastructureException.class,
                    () -> nullLoaderRegistrar.check(resolved.toString(), FAKE_CLASS, NOW));
            assertThat(ex).as(paddedDevice).isNotNull();
            assertThat(ex.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
            assertThat(ex.args()).containsExactly(DriverRegistrar.REFUSED_REASON);
        }
        for (String trailingBareDevice : List.of("CON   ", "CON.")) {
            assertThat(DriverRegistrar.containsReservedDeviceName(syntheticSingleSegmentPath(trailingBareDevice)))
                    .as(trailingBareDevice).isTrue();
            InfrastructureException ex = catchThrowableOfType(InfrastructureException.class,
                    () -> nullLoaderRegistrar.check(allowed + "/" + trailingBareDevice, FAKE_CLASS, NOW));
            assertThat(ex).as(trailingBareDevice).isNotNull();
            assertThat(ex.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
            assertThat(ex.args()).containsExactly(DriverRegistrar.REFUSED_REASON);
        }
    }

    private static Path syntheticSingleSegmentPath(String segmentName) {
        Path segment = (Path) Proxy.newProxyInstance(
                DriverRegistrarTest.class.getClassLoader(),
                new Class<?>[] { Path.class },
                (proxy, method, args) -> "toString".equals(method.getName()) ? segmentName : null);
        return (Path) Proxy.newProxyInstance(
                DriverRegistrarTest.class.getClassLoader(),
                new Class<?>[] { Path.class },
                (proxy, method, args) -> "iterator".equals(method.getName()) ? List.of(segment).iterator() : null);
    }

    @Test
    @DisplayName("Symlink or NTFS junction inside allowed directory pointing outside is still rejected after syntactic pre-check")
    void symlinkOrJunctionEscapeIsRejected(@TempDir Path dir) throws Exception {
        Path allowed = Files.createDirectories(dir.resolve("allowed"));
        OwnerOnlyFiles.restrict(allowed);
        Path outside = Files.createDirectories(dir.resolve("outside"));
        createDriverJar(outside.resolve("escape.jar"));

        Path linkDir = allowed.resolve("linked");
        boolean isWindowsAcl = FileSystems.getDefault().supportedFileAttributeViews().contains("acl")
                && !FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
        if (isWindowsAcl) {
            Process proc = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", linkDir.toString(), outside.toString())
                    .redirectErrorStream(true).start();
            assertThat(proc.waitFor(10, TimeUnit.SECONDS)).isTrue();
            assertThat(proc.exitValue()).isZero();
        } else {
            Files.createSymbolicLink(linkDir, outside);
        }

        DriverRegistrar registrar = new DriverRegistrar(new DriverLoader(), JDBC_URL, allowed);
        InfrastructureException ex = catchThrowableOfType(InfrastructureException.class,
                () -> registrar.check(linkDir.resolve("escape.jar").toString(), FAKE_CLASS, NOW));
        assertThat(ex).isNotNull();
        assertThat(ex.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
        assertThat(ex.args()).containsExactly(DriverRegistrar.REFUSED_REASON);
    }

    @Test
    @DisplayName("Valid driver jar strictly inside allowed directory passes pre-checks and delegates to DriverLoader")
    void validJarInsideAllowedDirectorySucceeds(@TempDir Path dir) throws IOException {
        Path allowed = Files.createDirectories(dir.resolve("allowed"));
        OwnerOnlyFiles.restrict(allowed);
        Path jar = createDriverJar(allowed.resolve("driver.jar"));

        DriverRegistrar registrar = new DriverRegistrar(new DriverLoader(), JDBC_URL, allowed);
        DriverRegistration registration = registrar.check(jar.toString(), FAKE_CLASS, NOW);

        assertThat(registration.className()).isEqualTo(FAKE_CLASS);
        assertThat(registration.jar()).isEqualTo(jar.toRealPath());
        assertThat(registration.sha256()).isEqualTo(Sha256.ofBytes(Files.readAllBytes(jar)).hex());
    }

    @Test
    @DisplayName("Valid driver jar referenced through a linked allowed directory passes syntactic pre-check and resolves real path")
    void validJarInsideLinkedAllowedDirectorySucceeds(@TempDir Path dir) throws Exception {
        Path realAllowed = Files.createDirectories(dir.resolve("real-allowed"));
        OwnerOnlyFiles.restrict(realAllowed);
        Path jar = createDriverJar(realAllowed.resolve("driver.jar"));

        Path linkedAllowed = dir.resolve("linked-allowed");
        boolean isWindowsAcl = FileSystems.getDefault().supportedFileAttributeViews().contains("acl")
                && !FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
        if (isWindowsAcl) {
            Process proc = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", linkedAllowed.toString(),
                    realAllowed.toString()).redirectErrorStream(true).start();
            assertThat(proc.waitFor(10, TimeUnit.SECONDS)).isTrue();
            assertThat(proc.exitValue()).isZero();
        } else {
            Files.createSymbolicLink(linkedAllowed, realAllowed);
        }

        DriverRegistrar registrar = new DriverRegistrar(new DriverLoader(), JDBC_URL, linkedAllowed);
        DriverRegistration registration = registrar.check(linkedAllowed.resolve("driver.jar").toString(),
                FAKE_CLASS, NOW);

        assertThat(registration.className()).isEqualTo(FAKE_CLASS);
        assertThat(registration.jar()).isEqualTo(jar.toRealPath());
        assertThat(registration.sha256()).isEqualTo(Sha256.ofBytes(Files.readAllBytes(jar)).hex());
    }
}
