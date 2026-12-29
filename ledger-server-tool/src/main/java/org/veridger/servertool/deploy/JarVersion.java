// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.files.PathGuards;
import org.veridger.release.SemVer;

/** The release that a JAR of the product, or the file with the version of an installation, names. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class JarVersion {

    /** Far more than the manifest of a program has, which holds no digest of an entry. */
    private static final int MAX_MANIFEST_BYTES = 1024 * 1024;

    /**
     * The {@code Implementation-Version} of the manifest, or nothing when the JAR has no manifest or its manifest names none.
     *
     * @throws IOException also when the JAR is a link, is below one, or names a version that is not {@code X.Y.Z}
     */
    public static Optional<SemVer> read(Path jar) throws IOException {
        PathGuards.requireNoLinkAncestors(jar);
        if (!PathGuards.requireNotLink(jar).isRegularFile()) {
            throw new IOException("JAR file is not a regular file: " + jar);
        }
        // java.util.zip opens by path, not by a handle. The JAR is one that this account is about to run, so whoever can swap it
        // between the check above and here can as well change what runs.
        try (ZipFile archive = new ZipFile(jar.toFile())) {
            ZipEntry entry = archive.getEntry(JarFile.MANIFEST_NAME);
            if (entry == null) {
                return Optional.empty();
            }
            String version = manifest(archive, entry).getMainAttributes().getValue(Attributes.Name.IMPLEMENTATION_VERSION);
            if (version == null) {
                return Optional.empty();
            }
            Optional<SemVer> release = parse(version.strip());
            if (release.isEmpty()) {
                throw new IOException("JAR manifest Implementation-Version is not X.Y.Z: " + jar);
            }
            return release;
        }
    }

    private static Manifest manifest(ZipFile archive, ZipEntry entry) throws IOException {
        try (InputStream stream = archive.getInputStream(entry)) {
            byte[] bytes = stream.readNBytes(MAX_MANIFEST_BYTES + 1);
            if (bytes.length > MAX_MANIFEST_BYTES) {
                throw new IOException("JAR manifest exceeds size limit");
            }
            return new Manifest(new ByteArrayInputStream(bytes));
        }
    }

    /** {@code text} as a version, which is written {@code X.Y.Z}: the tag of a release ({@code vX.Y.Z}) is none. */
    static Optional<SemVer> parse(String text) {
        return SemVer.parse(text).filter(version -> Objects.equals(version.text(), text));
    }
}
