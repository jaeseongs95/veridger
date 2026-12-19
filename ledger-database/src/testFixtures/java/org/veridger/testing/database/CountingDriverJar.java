// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing.database;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.veridger.domain.value.Sha256;

/**
 * A driver jar that counts how often the loader of the product loads it: the PostgreSQL driver of the test database with
 * {@link CountingDriver} as the registered class. A test registers it with {@link #registration()} and reads the loads with
 * {@link #loads()}: one entry per load, the private copy the load was made from. Every jar has a key of its own, so the counts
 * of tests that run at the same time stay apart.
 */
public final class CountingDriverJar {

    private final Path jar;
    private final String id;
    private final String sha256;

    private CountingDriverJar(Path jar, String id, String sha256) {
        this.jar = jar;
        this.id = id;
        this.sha256 = sha256;
    }

    /** A jar in {@code directory} whose driver loads and connects as the PostgreSQL driver does. */
    public static CountingDriverJar loading(Path directory) {
        return write(directory, false);
    }

    /** A jar in {@code directory} whose driver counts its load and then refuses to be made (DRIVER_INVALID). */
    public static CountingDriverJar refusing(Path directory) {
        return write(directory, true);
    }

    private static CountingDriverJar write(Path directory, boolean refusing) {
        String id = UUID.randomUUID().toString();
        Path jar = directory.resolve("counting-" + id + ".jar");
        String driverEntry = CountingDriver.class.getName().replace('.', '/') + ".class";
        try (OutputStream file = Files.newOutputStream(jar); JarOutputStream out = new JarOutputStream(file);
                ZipFile postgres = new ZipFile(PostgresDriver.jar().toFile())) {
            Enumeration<? extends ZipEntry> entries = postgres.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!entry.isDirectory() && !signature(entry.getName())) {
                    out.putNextEntry(new JarEntry(entry.getName()));
                    try (InputStream in = postgres.getInputStream(entry)) {
                        in.transferTo(out);
                    }
                    out.closeEntry();
                }
            }
            out.putNextEntry(new JarEntry(driverEntry));
            try (InputStream in = Objects.requireNonNull(
                    CountingDriverJar.class.getClassLoader().getResourceAsStream(driverEntry), driverEntry)) {
                in.transferTo(out);
            }
            out.closeEntry();
            out.putNextEntry(new JarEntry(CountingDriver.KEY_RESOURCE));
            out.write(((refusing ? CountingDriver.REFUSING : "") + id).getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        try {
            return new CountingDriverJar(jar, id, Sha256.ofBytes(Files.readAllBytes(jar)).hex());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A signature file of the original jar would not match the jar made here. */
    private static boolean signature(String name) {
        String upper = name.toUpperCase(Locale.ROOT);
        return upper.startsWith("META-INF/") && (upper.endsWith(".SF") || upper.endsWith(".RSA") || upper.endsWith(".DSA")
                || upper.endsWith(".EC"));
    }

    /** The registration of this jar as {@code ledger.jdbc.driver.*} property values (forward slashes in the path). */
    public String[] registration() {
        return new String[] {"ledger.jdbc.driver.jar=" + jar.toString().replace('\\', '/'),
                "ledger.jdbc.driver.class-name=" + CountingDriver.class.getName(), "ledger.jdbc.driver.sha256=" + sha256};
    }

    /** The loads of this jar so far: the private copy of each, in the order of the loads. */
    public List<Path> loads() {
        String loads = System.getProperty(CountingDriver.LOADS + id);
        if (loads == null) {
            return List.of();
        }
        return Arrays.stream(loads.split("\n")).map(location -> Path.of(URI.create(location))).toList();
    }
}
