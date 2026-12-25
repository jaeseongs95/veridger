// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** Stands in for the command line jar of a candidate release: it writes the arguments it is started with into its working folder. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class RecordingCandidate {

    /** The file of the arguments, one on each line. */
    static final String ARGUMENTS = "recorded-arguments.txt";

    static void main(String[] arguments) throws IOException {
        Files.write(Path.of(ARGUMENTS), List.of(arguments));
    }

    /** Writes a jar that runs this class. */
    static void writeJar(Path target) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, RecordingCandidate.class.getName());
        String entry = RecordingCandidate.class.getName().replace('.', '/') + ".class";
        try (InputStream compiled = Objects.requireNonNull(RecordingCandidate.class.getResourceAsStream("/" + entry));
                JarOutputStream jar = new JarOutputStream(Files.newOutputStream(target), manifest)) {
            jar.putNextEntry(new JarEntry(entry));
            compiled.transferTo(jar);
            jar.closeEntry();
        }
    }
}
