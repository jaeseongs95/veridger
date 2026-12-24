// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarInputStream;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * DRV-013 and SET-041: the built jars of the three applications are looked into, every nested jar and every class. None of them
 * carries a JDBC driver: no {@code META-INF/services/java.sql.Driver}, no class that implements {@code java.sql.Driver}, no
 * package of a driver. The command line tool carries the seed (the data of a first setup, moved into the DBMS of the operator) as
 * its two text files, which it reads from its class path without a database. The class files are read with the JDK's class file
 * API: the interfaces of a class are looked at, not its name.
 */
@VeridgerKind("E2E")
class DriverFreeJarsTest {

    /** The packages a JDBC driver of a DBMS lives in (the list is the one of the root build's forbidden runtime, by package). */
    private static final Pattern DRIVER_PACKAGE = Pattern.compile(
            "(org/postgresql|org/h2|com/mysql|org/mariadb|oracle/jdbc|com/microsoft/sqlserver|org/sqlite|org/apache/derby|org/hsqldb|com/ibm/db2)/.*");
    private static final String SERVICE_FILE = "META-INF/services/java.sql.Driver";
    /** The two text files of the seed, below SeedBundle.RESOURCE_DIRECTORY of ledger-seed. */
    private static final List<String> SEED_FILES = List.of("BOOT-INF/classes/org/veridger/seed/issue-categories.tsv",
            "BOOT-INF/classes/org/veridger/seed/install-defaults.properties");

    /** What the jars hold that a driver would be. */
    private record Findings(List<String> serviceFiles, List<String> driverClasses, List<String> driverPackages, List<String> seedFiles,
            List<String> otherSeedFiles) {
    }

    private static Path jar(String property) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("the test property " + property + " is not set (ledger-system-test/build.gradle.kts passes it)");
        }
        return Path.of(value);
    }

    private static Findings scan(Path outer) throws IOException {
        List<String> services = new ArrayList<>();
        List<String> classes = new ArrayList<>();
        List<String> packages = new ArrayList<>();
        List<String> seed = new ArrayList<>();
        List<String> otherSeed = new ArrayList<>();
        try (JarFile jar = new JarFile(outer.toFile())) {
            for (JarEntry entry : jar.stream().toList()) {
                String name = entry.getName();
                if (SEED_FILES.contains(name)) {
                    seed.add(name);
                } else if (name.endsWith(".mv.db")) {
                    otherSeed.add(name);
                }
                if (name.endsWith(".jar")) {
                    try (JarInputStream nested = new JarInputStream(new ByteArrayInputStream(jar.getInputStream(entry).readAllBytes()))) {
                        for (JarEntry inner = nested.getNextJarEntry(); inner != null; inner = nested.getNextJarEntry()) {
                            look(name + "!" + inner.getName(), inner.getName(), nested.readAllBytes(), services, classes, packages);
                        }
                    }
                } else if (!entry.isDirectory()) {
                    look(name, name, jar.getInputStream(entry).readAllBytes(), services, classes, packages);
                }
            }
        }
        return new Findings(services, classes, packages, seed, otherSeed);
    }

    private static void look(String shown, String name, byte[] bytes, List<String> services, List<String> classes, List<String> packages) {
        String path = name.startsWith("BOOT-INF/classes/") ? name.substring("BOOT-INF/classes/".length()) : name;
        if (SERVICE_FILE.equals(name)) {
            services.add(shown + " -> " + new String(bytes, StandardCharsets.UTF_8).strip());
        }
        if (DRIVER_PACKAGE.matcher(path).matches()) {
            packages.add(shown);
        }
        if (name.endsWith(".class") && implementsDriver(bytes)) {
            classes.add(shown);
        }
    }

    private static boolean implementsDriver(byte[] classFile) {
        return ClassFile.of().parse(classFile).interfaces().stream().anyMatch(type -> "java/sql/Driver".equals(type.asInternalName()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0006")
    @Test
    @DisplayName("DRV-013 the jars of the MCP server and of the admin web hold no JDBC driver: no service file, no class that implements java.sql.Driver, no package of a driver")
    void theServersCarryNoDriver() throws IOException {
        for (String property : List.of("ledger.mcp.jar", "ledger.admin.jar")) {
            Findings found = scan(jar(property));

            assertThat(found.serviceFiles()).as(property + " service files").isEmpty();
            assertThat(found.driverClasses()).as(property + " driver classes").isEmpty();
            assertThat(found.driverPackages()).as(property + " driver packages").isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0043")
    @Test
    @DisplayName("DRV-013 (changed by SET-041) the jar of the command line tool holds no JDBC driver, H2 included, and carries the seed as its two text files, no database file")
    void theCommandLineToolCarriesNoDriverAndTheSeedAsText() throws IOException {
        Findings found = scan(jar("ledger.cli.jar"));

        assertThat(found.seedFiles()).as("the seed files are packed").containsExactlyInAnyOrderElementsOf(SEED_FILES);
        assertThat(found.otherSeedFiles()).as("no database file of a seed").isEmpty();
        assertThat(found.serviceFiles()).as("service files").isEmpty();
        assertThat(found.driverClasses()).as("driver classes").isEmpty();
        assertThat(found.driverPackages()).as("driver packages").isEmpty();
    }
}
