// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.seed;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The seed: the initial data of a new installation, the default common codes and the defaults of the installation. It is read
 * from its two text files ({@link SeedSources#CATEGORIES} and {@link SeedSources#DEFAULTS_FILE}) and checked line by line; the
 * program reads them as class path resources below {@value #RESOURCE_DIRECTORY}. The seed is read once, on the first question,
 * and then lives in memory; nothing is written. The data is moved into the ledger database, which is always a DBMS that the
 * operator installs, by {@code ledger-server-tool setup}.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class SeedBundle {

    /** The class path folder the two files are packed in, with its trailing separator. */
    public static final String RESOURCE_DIRECTORY = "org/veridger/seed/";

    private record Content(List<SeedCode> codes, Map<String, String> defaults) {
    }

    /** Gives the bytes of one file of the seed by its name. */
    @FunctionalInterface
    private interface Source {

        byte[] read(String name) throws IOException;
    }

    private final Supplier<Content> source;
    private @Nullable Content content;

    /** The seed that is packed with the program: the resources below {@value #RESOURCE_DIRECTORY} of the class path. */
    public static SeedBundle packaged() {
        return packaged(SeedBundle.class.getClassLoader());
    }

    static SeedBundle packaged(ClassLoader loader) {
        return new SeedBundle(() -> read(name -> resource(loader, name)));
    }

    /** The seed in a folder of the file system that holds the two files (the sources of the repository, a test). */
    public static SeedBundle ofDirectory(Path directory) {
        return new SeedBundle(() -> read(name -> Files.readAllBytes(directory.resolve(name))));
    }

    /** The codes of the seed, in their sort order. */
    public synchronized List<SeedCode> codes() {
        return content().codes();
    }

    /** The defaults of the installation by name, in the order of their names. */
    public synchronized Map<String, String> installDefaults() {
        return content().defaults();
    }

    /**
     * One default of the installation.
     *
     * @throws SeedUnavailableException when the seed has no such default
     */
    public String installDefault(String name) {
        String value = installDefaults().get(name);
        if (value == null) {
            throw new SeedUnavailableException("the seed has no install default named " + name);
        }
        return value;
    }

    /** The digest of the codes ({@link SeedDigest}). */
    public String digest() {
        return SeedDigest.of(codes());
    }

    private Content content() {
        Content current = content;
        if (current == null) {
            current = source.get();
            content = current;
        }
        return current;
    }

    private static Content read(Source source) {
        List<SeedCode> codes = SeedSources.codes(bytes(source, SeedSources.CATEGORIES));
        Map<String, String> defaults = SeedSources.defaults(bytes(source, SeedSources.DEFAULTS_FILE));
        return new Content(codes, Collections.unmodifiableMap(new TreeMap<>(defaults)));
    }

    private static byte[] bytes(Source source, String name) {
        try {
            return source.read(name);
        } catch (IOException e) {
            throw new SeedUnavailableException("the seed source " + name + " cannot be read: " + e.getMessage(), e);
        }
    }

    private static byte[] resource(ClassLoader loader, String name) throws IOException {
        try (InputStream stream = loader.getResourceAsStream(RESOURCE_DIRECTORY + name)) {
            if (stream == null) {
                throw new NoSuchFileException(RESOURCE_DIRECTORY + name, null, "not on the class path of the program");
            }
            return stream.readAllBytes();
        }
    }
}
