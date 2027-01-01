// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.database.schema.GrantTemplate;

/**
 * Compares what the database step of an update depends on in the installed and verified candidate applications: the migration
 * files and the grant template of the application account. The {@code migrate} command that a schema update runs applies the
 * grant template after the migration files, also when no file is pending, so an update whose grant template changed needs it
 * even when the schema version stays the same.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class UpdateMigrationCatalog {
    private static final Pattern DATABASE_JAR = Pattern.compile("BOOT-INF/lib/ledger-database(?:-[^/]+)?\\.jar");
    private static final Pattern SQL_FILE = Pattern.compile("db/V([1-9][0-9]*)__[a-z0-9_]+\\.sql");
    private static final int MAX_SQL_BYTES = 4 * 1024 * 1024;

    private record Migration(String name, String digest) {
    }

    /** The migration files in version order and the digest of the grant template, {@code null} when there is none. */
    private record Catalog(List<Migration> migrations, @Nullable String grants) {
    }

    /**
     * Whether the candidate needs the database step: it appends migration files, or its grant template differs from the
     * installed one (or the installed application has none).
     *
     * @throws IOException when the candidate JARs disagree, the candidate has no grant template, or the candidate removes or
     *         rewrites a migration file that was already shipped
     */
    static boolean requiresMigration(Path installed, Path candidate) throws IOException {
        Catalog current = catalog(DeployLayout.serverCommands(installed));
        Catalog target = catalog(DeployLayout.serverCommands(candidate));
        if (!Objects.equals(target, catalog(candidate.resolve(DeployLayout.MCP_JAR)))
                || !Objects.equals(target, catalog(candidate.resolve(DeployLayout.ADMIN_JAR)))) {
            throw new IOException("Update JARs disagree about the schema");
        }
        if (target.grants() == null) {
            throw new IOException("Update JARs have no grant template " + GrantTemplate.LOCATION);
        }
        List<Migration> shipped = current.migrations();
        List<Migration> next = target.migrations();
        if (next.size() < shipped.size() || !Objects.equals(next.subList(0, shipped.size()), shipped)) {
            throw new IOException("Update would remove or rewrite previously shipped migrations");
        }
        return next.size() > shipped.size() || !Objects.equals(current.grants(), target.grants());
    }

    /**
     * Whether the candidate has schema files that the installed application does not have, so that its setup raises the schema
     * and the installed servers may refuse to start afterwards. A program that is missing or cannot be read counts as one that
     * does: nothing says then that the schema stays as it is.
     */
    public static boolean addsMigrations(Path installed, Path candidate) {
        try {
            return catalog(DeployLayout.serverCommands(candidate)).migrations().size()
                    > catalog(DeployLayout.serverCommands(installed)).migrations().size();
        } catch (IOException _) {
            return true;
        }
    }

    /**
     * Opened by path, as {@code java.util.zip} offers no more: the JARs are the installed ones and the ones about to be installed
     * and run, so whoever can swap them during the read can as well change what runs.
     */
    private static Catalog catalog(Path jar) throws IOException {
        try (ZipFile archive = new ZipFile(jar.toFile())) {
            var libraries = archive.stream().filter(entry -> DATABASE_JAR.matcher(entry.getName()).matches()).toList();
            if (libraries.size() != 1) {
                throw new IOException("Expected one ledger-database library in " + jar.getFileName());
            }
            try (ZipInputStream database = new ZipInputStream(archive.getInputStream(libraries.getFirst()))) {
                return read(database);
            }
        }
    }

    private static Catalog read(ZipInputStream database) throws IOException {
        var files = new TreeMap<Integer, Migration>();
        String grants = null;
        for (var entry = database.getNextEntry(); entry != null; entry = database.getNextEntry()) {
            var name = SQL_FILE.matcher(entry.getName());
            boolean template = GrantTemplate.LOCATION.equals(entry.getName());
            if (!name.matches() && !template) {
                continue;
            }
            byte[] sql = database.readNBytes(MAX_SQL_BYTES + 1);
            boolean duplicate;
            if (template) {
                duplicate = grants != null;
                grants = sha256(sql);
            } else {
                var migration = new Migration(entry.getName(), sha256(sql));
                duplicate = files.putIfAbsent(Integer.parseInt(name.group(1)), migration) != null;
            }
            if (sql.length > MAX_SQL_BYTES || duplicate) {
                throw new IOException("Oversized or duplicate migration " + entry.getName());
            }
        }
        if (files.isEmpty() || files.lastKey() != files.size()) {
            throw new IOException("Packaged migrations must be contiguous from V1");
        }
        return new Catalog(List.copyOf(files.values()), grants);
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
