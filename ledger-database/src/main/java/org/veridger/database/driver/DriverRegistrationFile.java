// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.files.NewFile;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PinnedDirectory.NewFileMode;
import tools.jackson.core.JacksonException;
import tools.jackson.core.TokenStreamLocation;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * The registration file of the JDBC driver ({@code jdbc-driver.yaml}): the file that every process of the product reads
 * through {@code spring.config.import}, in the shape of {@code ledger.jdbc.driver.*} (the keys of
 * {@link DriverRegistration}). It holds no secret. It is replaced atomically (a temporary file of the same directory,
 * then a move), and on a file system with POSIX permissions it is readable by the owner and the group only.
 *
 * <p>One bean serves the admin web and the command line tool. Where the file is differs by program (each has its own
 * setting), so each program supplies one {@link Location}; the YAML mapper is made here, once, because Spring Boot has no
 * YAML mapper bean (its Jackson autoconfiguration makes the JSON one) and both programs read and write the same file.
 *
 * <p>Registering a driver is the audit row of the owner's trail and the replacement of this file. A file cannot be rolled
 * back, so {@link #register} orders the two the way principle 4.4 asks (no file I/O inside a transaction, the follow-up
 * work after the commit): the new file is written next to the old one first, outside any transaction; the audit row is
 * written by a service method of the caller that opens and commits its own transaction ({@code @Transactional}, the
 * transaction boundary is the service's and never this file's); and the old file is replaced by the new one only after
 * that method has returned, which is after the commit. A service method that throws (the row is refused, the commit
 * fails) leaves the old file as it was and removes the new one. A replacement that fails after the commit is logged at
 * ERROR and thrown to the caller (the row stays, it records the attempt), never swallowed.
 */
@Component
@Slf4j
public final class DriverRegistrationFile {

    /**
     * Where the file is. A program supplies one, from its own setting ({@code ledger.admin.driver-file},
     * {@code ledger.cli.driver.file}): the key of a setting is the program's business, the file is the same.
     */
    public record Location(Path file) {

        public Location {
            file = Objects.requireNonNull(file, "file").toAbsolutePath();
        }
    }

    /** The file as the configuration reads it: {@code ledger.jdbc.driver.<key>}. */
    record Document(Ledger ledger) {

        record Ledger(Jdbc jdbc) {
        }

        record Jdbc(Driver driver) {
        }

        record Driver(@Nullable String jar, @Nullable String className, @Nullable String sha256, @Nullable Instant registeredAt) {
        }
    }

    /** What the file holds. */
    public record Entry(String jar, String className, String sha256, Instant registeredAt) {
    }

    /**
     * A new file that is written but not yet in place: its folder, held open so that the replacement happens where the file was
     * written, and its temporary name. Closing it removes a file that was not put into place and lets the folder go.
     */
    private record Pending(PinnedDirectory folder, String temporary, Path target) implements AutoCloseable {

        /**
         * The one atomic move. It fails where the file system cannot do it, and that is not hidden: a half-written registration
         * would stop the next start.
         */
        void replace() {
            try {
                folder.moveWithin(temporary, target.getFileName().toString(), NewFile.Existing.ANY_FILE);
            } catch (IOException e) {
                // logged here because the caller of a commit sees only that it failed; the same failure goes on to it
                LOG.error("the driver registration file {} could not be replaced; it is as it was (when this follows a "
                        + "committed audit row, the row records the attempt)", target, e);
                throw new InfrastructureException(InfrastructureCode.INTERNAL_ERROR, List.of(), e);
            }
        }

        @Override
        public void close() {
            try (folder) {
                folder.deleteIfExists(temporary);
            } catch (IOException e) {
                LOG.warn("cannot remove the temporary registration file {}", target.resolveSibling(temporary), e);
            }
        }
    }

    /** Kebab-case keys, no line splitting; the one YAML mapper of the registration file. */
    private static final YAMLMapper YAML = YAMLMapper.builder()
            .propertyNamingStrategy(tools.jackson.databind.PropertyNamingStrategies.KEBAB_CASE)
            .disable(tools.jackson.dataformat.yaml.YAMLWriteFeature.SPLIT_LINES).build();

    private final Path file;

    public DriverRegistrationFile(Location location) {
        this.file = location.file();
    }

    public Path path() {
        return file;
    }

    /**
     * The registered driver, absent when nothing is registered yet.
     *
     * @throws InfrastructureException DRIVER_INVALID when the file cannot be read as a registration: it is no YAML text, or a value
     *         of the driver is missing
     */
    public Optional<Entry> read() {
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        Optional<Document.Driver> driver;
        try {
            JsonNode values = YAML.readTree(file).at("/ledger/jdbc/driver");
            driver = values.isObject() ? Optional.of(YAML.treeToValue(values, Document.Driver.class)) : Optional.empty();
        } catch (JacksonException e) {
            throw new InfrastructureException(InfrastructureCode.DRIVER_INVALID,
                    List.of(ErrorPhrase.REGISTRATION_UNREADABLE.text(file)), place(e));
        }
        return Optional.of(driver.flatMap(DriverRegistrationFile::entry)
                .orElseThrow(() -> new InfrastructureException(InfrastructureCode.DRIVER_INVALID, List.of(
                        ErrorPhrase.REGISTRATION_INCOMPLETE.text(file)))));
    }

    /**
     * Where the parser stopped, as the cause of the refusal. Its own exception is not kept: its message quotes the file, and the
     * cause of a refusal is written to the log.
     */
    private static IllegalStateException place(JacksonException invalid) {
        TokenStreamLocation location = invalid.getLocation();
        return new IllegalStateException("the registration file is not valid YAML of a registration"
                + (location == null ? "" : ", line " + location.getLineNr()));
    }

    /** The values of the driver, or none when one of them is missing. */
    private static Optional<Entry> entry(Document.Driver driver) {
        String jar = driver.jar();
        String className = driver.className();
        String sha256 = driver.sha256();
        Instant registeredAt = driver.registeredAt();
        return jar == null || className == null || sha256 == null || registeredAt == null ? Optional.empty()
                : Optional.of(new Entry(jar, className, sha256, registeredAt));
    }

    /**
     * Registers the driver: the new file is written outside any transaction, {@code auditRow} writes the audit row in a
     * transaction of its own (a call of a {@code @Transactional} service method), and the file is replaced after that
     * call has returned, that is after the commit. When the commit does not happen (the audit row fails, the commit is
     * refused, the transaction is rolled back) the call throws, the registration file is not touched and the new file is
     * removed. When the replacement itself fails after the commit, the failure is logged at ERROR and thrown; the audit
     * row stays and records the attempt.
     *
     * <p>Pass a no-op, or a log line, when there is no database (the admin web in setup mode): there is then no audit row
     * to wait for, and the file is replaced at once.
     *
     * @param auditRow writes the audit row; it must open and commit its own transaction and must not leave one open (this
     *                 file is neither written nor replaced inside it)
     * @throws InfrastructureException INTERNAL_ERROR when the new file cannot be written, or cannot replace the old one
     *         (an atomic move that the file system does not support is a failure too, never a copy)
     * @throws IllegalStateException when called inside a transaction
     */
    public void register(DriverRegistration registration, Runnable auditRow) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("the driver registration file is written outside a transaction: "
                    + "the audit row opens its own");
        }
        // whatever happens, the new file is not left behind: closing it finds nothing after the replacement, and removes it when
        // the audit row or the replacement failed
        try (Pending pending = prepare(registration)) {
            auditRow.run();
            pending.replace();
        }
    }

    /**
     * Replaces the registration at once, with no transaction around it (the same temporary file and atomic move as
     * {@link #register}). For a caller that has no audit row to wait for; a caller that has one uses {@link #register}.
     */
    public void write(DriverRegistration registration) {
        try (Pending pending = prepare(registration)) {
            pending.replace();
        }
    }

    /** The new file next to the old one (same directory, so the move is atomic), readable by the owner and the group. */
    private Pending prepare(DriverRegistration registration) {
        Document document = new Document(new Document.Ledger(new Document.Jdbc(new Document.Driver(
                Objects.requireNonNull(registration.jar(), "jar").toString(),
                Objects.requireNonNull(registration.className(), "className"),
                Objects.requireNonNull(registration.sha256(), "sha256"),
                Objects.requireNonNull(registration.registeredAt(), "registeredAt")))));
        String temporary = "..jdbc-driver-" + UUID.randomUUID() + ".tmp";
        try {
            Files.createDirectories(file.getParent());
            // the folder is set by the owner and may be reached through a link
            PinnedDirectory folder = PinnedDirectory.open(file.getParent().toRealPath());
            Pending pending = new Pending(folder, temporary, file);
            try {
                folder.writeAtomic(temporary, NewFileMode.GROUP_READABLE, out -> out.write(YAML.writeValueAsBytes(document)));
            } catch (IOException | RuntimeException unwritten) {
                pending.close();
                throw unwritten;
            }
            return pending;
        } catch (IOException e) {
            throw new InfrastructureException(InfrastructureCode.INTERNAL_ERROR, List.of(), e);
        }
    }
}
