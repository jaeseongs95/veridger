// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** The jar of a stub that the launcher starts as the resident program. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class StubJar {

    /** Writes a client jar and, next to it, a program file that runs {@code stub}; returns the client jar. */
    static Path create(Path dir, Class<?> stub) throws IOException {
        Path clientJar = ClientSetup.placeholderJars(dir);
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, stub.getName());
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(dir.resolve(ResidentJar.FILE_NAME)), manifest)) {
            for (Class<?> packed : List.of(stub, Program.class)) {
                String entryName = packed.getName().replace('.', '/') + ".class";
                jar.putNextEntry(new JarEntry(entryName));
                try (InputStream in = packed.getClassLoader().getResourceAsStream(entryName)) {
                    assertThat(in).as("compiled class bytes for " + entryName).isNotNull();
                    in.transferTo(jar);
                }
                jar.closeEntry();
            }
        }
        return clientJar;
    }

    /** What the stubs do alike. The jar of a stub holds this class and its own, so both use the JDK alone. */
    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    static final class Program {

        /** Gets the stub ready: writes the address file that names its process at {@code port}. */
        static void publish(Path stateDir, String port, String build) throws IOException {
            byte[] secret = new byte[32];
            new SecureRandom().nextBytes(secret);
            put(stateDir, "address", "port=" + port + "\npid=" + ProcessHandle.current().pid() + "\nprocessStart="
                    + ProcessHandle.current().info().startInstant().map(Instant::toEpochMilli).orElse(0L) + "\nbuild=" + build
                    + "\nsecret=" + Base64.getUrlEncoder().withoutPadding().encodeToString(secret) + "\n");
        }

        /** Writes the process id of the stub into {@code file} of the state folder, so that the test can end it. */
        static void name(Path stateDir, String file) throws IOException {
            put(stateDir, file, Long.toString(ProcessHandle.current().pid()));
        }

        /** Writes the file in one step: a reader sees no file, or all of it. */
        private static void put(Path stateDir, String file, String text) throws IOException {
            Path partial = stateDir.resolve("partial-" + file);
            Files.writeString(partial, text, StandardCharsets.UTF_8);
            Files.move(partial, stateDir.resolve(file), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
