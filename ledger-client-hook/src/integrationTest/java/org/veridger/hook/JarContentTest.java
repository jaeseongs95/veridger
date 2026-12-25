// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * HK-018 (contents) and the static half of HK-021 (manifest, class file version). The jar is the executable jar of the
 * Spring Boot plugin: the classes of the module are in {@code BOOT-INF/classes}, every dependency is a nested jar in
 * {@code BOOT-INF/lib}, and the launcher of Spring Boot is at the top.
 */
@VeridgerKind("INT")
class JarContentTest {

    private static final Path JAR = Path.of(System.getProperty("ledger.hook.resident.jar"));

    private static final String CLASSES = "BOOT-INF/classes/";
    private static final String LIB = "BOOT-INF/lib/";

    private static final Pattern SECRET_NAME = Pattern.compile("secret|token|credential|password",
            Pattern.CASE_INSENSITIVE);
    /** The nested jars that the program must never carry: a JDBC driver or pool or data access. */
    private static final Pattern FORBIDDEN_LIBRARY = Pattern.compile("(postgresql|h2|mysql-connector-j|mariadb-java-client|ojdbc[0-9]*"
            + "|mssql-jdbc|HikariCP|spring-jdbc|spring-data-[a-z-]+|spring-tx)-[0-9][A-Za-z0-9._-]*\\.jar");

    private static List<String> entries() throws IOException {
        List<String> names = new ArrayList<>();
        try (JarFile jar = new JarFile(JAR.toFile())) {
            for (JarEntry entry : Collections.list(jar.entries())) {
                if (!entry.isDirectory()) {
                    names.add(entry.getName());
                }
            }
        }
        return names;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9375")
    @Test
    @DisplayName("HK-018 no JDBC driver, no data access, and no file with a key or a secret")
    void nothingElse() throws IOException {
        List<String> names = entries();
        assertThat(names).noneMatch(n -> n.startsWith(LIB) && FORBIDDEN_LIBRARY.matcher(n.substring(LIB.length())).matches())
                .noneMatch(n -> n.endsWith(".env") || n.endsWith(".pem") || n.endsWith(".key"))
                // class names such as JsonToken are fine; a non-class resource with such a name is not
                .noneMatch(n -> !n.endsWith(".class") && !n.startsWith("META-INF/services/") && SECRET_NAME.matcher(n).find());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9376")
    @Test
    @DisplayName("HK-021 the manifest allows native access")
    void manifest() throws IOException {
        try (JarFile jar = new JarFile(JAR.toFile())) {
            Attributes main = jar.getManifest().getMainAttributes();
            assertThat(main.getValue("Enable-Native-Access")).isEqualTo("ALL-UNNAMED");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9377")
    @Test
    @DisplayName("HK-021 the module's classes are Java 25 class files (major 69): older JDKs refuse them with UnsupportedClassVersionError")
    void classFilesNeedJava25() throws IOException {
        try (JarFile jar = new JarFile(JAR.toFile())) {
            List<JarEntry> own = Collections.list(jar.entries()).stream()
                    .filter(e -> e.getName().startsWith(CLASSES + "org/veridger/hook/") && e.getName().endsWith(".class")).toList();
            assertThat(own).isNotEmpty();
            for (JarEntry entry : own) {
                try (InputStream in = jar.getInputStream(entry)) {
                    byte[] header = in.readNBytes(8);
                    int major = ((header[6] & 0xFF) << 8) | (header[7] & 0xFF);
                    assertThat(major).as(entry.getName()).isEqualTo(69);
                }
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9378")
    @Test
    @DisplayName("HK-018 the licence and notice texts of the dependencies are kept in the jar under META-INF/third-party")
    void licenceTextsAreKept() throws IOException {
        List<String> names = entries();
        assertThat(names).anyMatch(n -> hasThirdPartyNotice(n, "META-INF/third-party/jackson-databind-"));
        assertThat(names).anyMatch(n -> hasThirdPartyNotice(n, "META-INF/third-party/jackson-core-"));
    }

    private static boolean hasThirdPartyNotice(String entryName, String prefix) {
        if (!entryName.startsWith(prefix)) {
            return false;
        }
        int slash = entryName.indexOf('/', prefix.length());
        if (slash < 0 || entryName.indexOf('/', slash + 1) >= 0) {
            return false;
        }
        String file = entryName.substring(slash + 1);
        return file.contains("LICENSE") || file.contains("NOTICE");
    }
}
