// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.admin.Shown;
import org.veridger.database.repository.AttachmentLocationRepository;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.VisibleText;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Selects a directory for new uploads without moving earlier files: one that the host provisioned and listed in
 * {@code allowed-directories}, or a place that the owner's screen makes below {@code <attachment directory>/locations} by its
 * name alone ({@link #create}).
 *
 * <p>A place made by name needs nothing from the host: the folder is inside the directory that the service already may write.
 * The owner's screen runs in a process that may not write there (its unit has no write path for the attachments), so it only
 * checks the name and the folder and records the choice; the MCP server, which writes the files, makes the folder (owner-only)
 * when the next upload begins ({@link AttachmentStore#at}). Uploads that are already open and the files that exist stay where they are.
 */
@Service
@ConditionalOnAttachments
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class AttachmentLocations {

    public enum Change {
        SAVED, UNCHANGED, NOT_ALLOWED, UNAVAILABLE, OVERLAPPING,
        /** The name of a new place is not a plain lower-case name. */
        INVALID_NAME,
        /** The folder of that name exists and is neither empty nor a place of the product: it is somebody else's. */
        NOT_EMPTY
    }

    /** The name of a place made by the screen: one step, lower case, digits, underscore, hyphen; no dot, no drive, no separator. */
    public static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9_-]{0,62}");

    /** The names that a Windows file system reserves for devices (with any extension), refused on every system. */
    private static final Set<String> RESERVED = Set.of("con", "prn", "aux", "nul", "com1", "com2", "com3", "com4", "com5",
            "com6", "com7", "com8", "com9", "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9");

    /** What a place of the product holds: the folders of the files (two hex characters) and the quarantine. */
    private static final Pattern PRODUCT_FOLDER = Pattern.compile("[0-9a-f]{2}|orphans");

    private final AttachmentProperties properties;
    private final AttachmentLocationRepository locations;
    private final UploadStagingRepository uploads;
    private final OwnerAuditWriter audit;

    public String activePath() {
        return Objects.requireNonNullElse(locations.active(), properties.directory().toString());
    }

    /** The {@link Shown} of the place in use, for the forms that change it. */
    public String shown() {
        return Shown.of(activePath());
    }

    public List<Path> availablePaths() {
        return Stream.concat(Stream.of(properties.directory()), properties.allowedDirectories().stream()).distinct().toList();
    }

    /** The folder below which a new place is made, to show the owner where it will be. */
    public Path locationsFolder() {
        return properties.locationsDirectory();
    }

    /** The places that the screen made and that earlier uploads may be in, to offer them again. */
    public List<Path> createdPaths() {
        Path root = properties.locationsDirectory();
        return locations.registered().stream().map(AttachmentLocations::parse).filter(Objects::nonNull)
                .filter(path -> Objects.equals(path.getParent(), root)).toList();
    }

    public List<AttachmentStore> stores(AttachmentStore defaultStore) {
        return Stream.concat(Stream.of(defaultStore), locations.registered().stream().map(defaultStore::at)).toList();
    }

    /**
     * Makes a directory of the list the place of new uploads, or refuses it and changes nothing.
     *
     * @throws org.veridger.domain.error.ConflictException CHANGED_SINCE_READ when the place in use is no longer the one that the
     *         page showed ({@code shown}, see {@link #shown()})
     */
    @Transactional
    public Change select(@Nullable String input, @Nullable String shown, OwnerIdentity owner) {
        if (input == null || !VisibleText.hasVisibleGlyph(input) || input.length() > 1000) {
            return Change.NOT_ALLOWED;
        }
        Path path;
        try {
            path = Path.of(input);
        } catch (InvalidPathException invalid) {
            return Change.NOT_ALLOWED;
        }
        if (path.isAbsolute() && Objects.equals(path.normalize().getParent(), properties.locationsDirectory())) {
            // a place that the screen made (offered again in the list): the same checks as for its name
            return create(path.normalize().getFileName().toString(), shown, owner);
        }
        if (!path.isAbsolute() || !availablePaths().contains(path.normalize())) {
            return Change.NOT_ALLOWED;
        }
        path = path.normalize();
        boolean useDefault = Objects.equals(path, properties.directory());
        if (!useDefault && (overlaps(path, properties.directory()) || overlaps(path, properties.keyDirectory()))) {
            return Change.OVERLAPPING;
        }
        try {
            if (!useDefault && (!Objects.equals(path, path.toRealPath()) || !Files.isWritable(path)
                    || !Files.isReadable(path) || !Files.isDirectory(path))) {
                return Change.UNAVAILABLE;
            }
            if (!useDefault && (overlaps(path, followed(properties.directory()))
                    || overlaps(path, followed(properties.keyDirectory())))) {
                return Change.OVERLAPPING;
            }
        } catch (IOException unavailable) {
            return Change.UNAVAILABLE;
        }
        String directory = useDefault ? null : path.toString();
        uploads.lockQuotaGate();
        Shown.require(shown, shown(), "attachments", "storage");
        if (Objects.equals(directory, locations.active())) {
            return Change.UNCHANGED;
        }
        if (!useDefault) {
            Path candidate = path;
            if (locations.registered().stream().map(Path::of)
                    .anyMatch(other -> !Objects.equals(candidate, other) && overlaps(candidate, other))) {
                return Change.OVERLAPPING;
            }
        }
        String id = Sha256.ofBytes(path.toString().getBytes(StandardCharsets.UTF_8)).hex();
        locations.select(id, directory);
        audit.record(owner, OwnerAction.ATTACHMENT_LOCATION, "attachments", id);
        return Change.SAVED;
    }

    /**
     * Makes {@code <attachment directory>/locations/<name>} the place of new uploads, or refuses it and changes nothing. The name
     * is one plain step ({@link #NAME}, no device name); the folder is looked at without following a link: the attachment
     * directory, the {@code locations} folder and the place have to be what their real path says, so that nothing leads out of
     * the attachment directory (a link or a junction is refused). A folder that exists has to be empty or a place of the product
     * (the folders of the files and the quarantine). The folder itself is made by the MCP server when the next upload begins:
     * this process may not write there.
     *
     * @throws org.veridger.domain.error.ConflictException CHANGED_SINCE_READ as {@link #select} does
     */
    @Transactional
    public Change create(@Nullable String name, @Nullable String shown, OwnerIdentity owner) {
        if (name == null || !NAME.matcher(name).matches() || RESERVED.contains(name)) {
            return Change.INVALID_NAME;
        }
        Path root = properties.locationsDirectory();
        Path target = root.resolve(name);
        if (overlaps(target, properties.keyDirectory())) {
            return Change.OVERLAPPING;
        }
        try {
            Path realDirectory = properties.directory().toRealPath();
            if (!Files.isDirectory(realDirectory)) {
                return Change.UNAVAILABLE;
            }
            Path realRoot = realDirectory.resolve(AttachmentProperties.LOCATIONS_FOLDER);
            if (overlaps(realRoot.resolve(name), followed(properties.keyDirectory()))) {
                return Change.OVERLAPPING;
            }
            if (PrivateFiles.isPresent(root, LinkOption.NOFOLLOW_LINKS)
                    && (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || !Objects.equals(root.toRealPath(), realRoot))) {
                return Change.UNAVAILABLE;
            }
            if (PrivateFiles.isPresent(target, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)
                        || !Objects.equals(target.toRealPath(), realRoot.resolve(name))) {
                    return Change.UNAVAILABLE;
                }
                if (!registered(target) && !emptyOrOfTheProduct(target)) {
                    return Change.NOT_EMPTY;
                }
            }
        } catch (IOException unavailable) {
            return Change.UNAVAILABLE;
        }
        String directory = target.toString();
        uploads.lockQuotaGate();
        Shown.require(shown, shown(), "attachments", "storage");
        if (Objects.equals(directory, locations.active())) {
            return Change.UNCHANGED;
        }
        if (locations.registered().stream().map(AttachmentLocations::parse).filter(Objects::nonNull)
                .anyMatch(other -> !Objects.equals(target, other) && overlaps(target, other))) {
            return Change.OVERLAPPING;
        }
        String id = Sha256.ofBytes(directory.getBytes(StandardCharsets.UTF_8)).hex();
        locations.select(id, directory);
        audit.record(owner, OwnerAction.ATTACHMENT_LOCATION, "attachments", id);
        return Change.SAVED;
    }

    private boolean registered(Path directory) {
        return locations.registered().stream().map(AttachmentLocations::parse).anyMatch(other -> Objects.equals(directory, other));
    }

    /** A folder is the product's when nothing is in it, or when it holds only the folders of the files and the quarantine. */
    private static boolean emptyOrOfTheProduct(Path directory) throws IOException {
        try (Stream<Path> entries = Files.list(directory)) {
            return entries.allMatch(entry -> Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)
                    && PRODUCT_FOLDER.matcher(entry.getFileName().toString()).matches());
        }
    }

    private static @Nullable Path parse(String stored) {
        try {
            return Path.of(stored);
        } catch (InvalidPathException invalid) {
            return null;
        }
    }

    /** Where the path of a setting leads once its links are followed; the path itself while nothing is there. */
    private static Path followed(Path setting) throws IOException {
        return PrivateFiles.isPresent(setting) ? setting.toRealPath() : setting;
    }

    private static boolean overlaps(Path a, Path b) {
        return a.startsWith(b) || b.startsWith(a);
    }
}
