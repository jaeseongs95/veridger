// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.database.repository.AttachmentLocationRepository;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Sha256;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Selects a host-provisioned directory for new uploads without moving earlier files. */
@Service
@ConditionalOnAttachments
@Transactional(readOnly = true)
public class AttachmentLocations {

    public enum Change {
        SAVED, UNCHANGED, NOT_ALLOWED, UNAVAILABLE, OVERLAPPING
    }

    private final AttachmentProperties properties;
    private final AttachmentLocationRepository locations;
    private final UploadStagingRepository uploads;
    private final OwnerAuditWriter audit;
    private final List<Path> allowed;

    public AttachmentLocations(AttachmentProperties properties, AttachmentLocationRepository locations,
            UploadStagingRepository uploads, OwnerAuditWriter audit, Environment environment) {
        this.properties = properties;
        this.locations = locations;
        this.uploads = uploads;
        this.audit = audit;
        this.allowed = Binder.get(environment).bind("ledger.attachments.allowed-directories", Bindable.listOf(Path.class))
                .orElse(List.of()).stream().filter(Path::isAbsolute).map(Path::normalize).distinct().toList();
    }

    public String activePath() {
        return Objects.requireNonNullElse(locations.active(), properties.directory().toString());
    }

    public List<Path> availablePaths() {
        return Stream.concat(Stream.of(properties.directory()), allowed.stream()).distinct().toList();
    }

    public List<AttachmentStore> stores(AttachmentStore defaultStore) {
        return Stream.concat(Stream.of(defaultStore), locations.registered().stream().map(defaultStore::at)).toList();
    }

    @Transactional
    public Change select(String input, OwnerIdentity owner) {
        if (input == null || input.isBlank() || input.length() > 1000) {
            return Change.NOT_ALLOWED;
        }
        Path path;
        try {
            path = Path.of(input);
        } catch (InvalidPathException invalid) {
            return Change.NOT_ALLOWED;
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
        } catch (IOException unavailable) {
            return Change.UNAVAILABLE;
        }
        String directory = useDefault ? null : path.toString();
        uploads.lockQuotaGate();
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

    private static boolean overlaps(Path a, Path b) {
        return a.startsWith(b) || b.startsWith(a);
    }
}
