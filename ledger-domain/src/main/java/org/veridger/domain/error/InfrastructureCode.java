// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.error;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * Error tokens of category INFRASTRUCTURE: the driver, internal and integrity failures, and the failures of the
 * schema (its files, its history, the grants of the accounts, the time zone the schema work needs). The schema
 * codes are what the schema migration, the schema verification and the session clock check throw.
 */
@RequiredArgsConstructor
public enum InfrastructureCode implements ErrorCode {
    DRIVER_NOT_CONFIGURED("error.DRIVER_NOT_CONFIGURED"),
    DRIVER_INVALID("error.DRIVER_INVALID"),
    INTERNAL_ERROR("error.INTERNAL_ERROR"),
    INTEGRITY_VIOLATION("error.INTEGRITY_VIOLATION"),
    /** A schema file is not named {@code V<number>__<description>.sql}; {0} = the file name. */
    SCHEMA_FILE_NAME_INVALID("error.SCHEMA_FILE_NAME_INVALID"),
    /** Two schema files have one version; {0} = the version. */
    SCHEMA_VERSION_DUPLICATE("error.SCHEMA_VERSION_DUPLICATE"),
    /** The versions of the schema files are not 1, 2, 3 ...; {0} = the expected version, {1} = the version found. */
    SCHEMA_VERSION_GAP("error.SCHEMA_VERSION_GAP"),
    /** The schema files cannot be read; {0} = where they are read from. */
    SCHEMA_FILES_UNREADABLE("error.SCHEMA_FILES_UNREADABLE"),
    /** The database cannot be reached for the schema work. */
    SCHEMA_DATABASE_UNREACHABLE("error.SCHEMA_DATABASE_UNREACHABLE"),
    /** The database has no schema history: the migrate command was never run. */
    SCHEMA_HISTORY_MISSING("error.SCHEMA_HISTORY_MISSING"),
    /** The schema history table cannot be created. */
    SCHEMA_HISTORY_NOT_CREATED("error.SCHEMA_HISTORY_NOT_CREATED"),
    /** A version was applied but there is no schema file for it; {0} = the version, {1} = the file name recorded. */
    SCHEMA_APPLIED_FILE_MISSING("error.SCHEMA_APPLIED_FILE_MISSING"),
    /**
     * The file differs from what was applied. {0} = the version, {1} = the file name, {2} = the digest that was
     * applied, {3} = the digest of the file.
     */
    SCHEMA_DIGEST_MISMATCH("error.SCHEMA_DIGEST_MISMATCH"),
    /** The latest recorded outcome of a version is FAILED; {0} = the version, {1} = the file name. */
    SCHEMA_RECORDED_FAILED("error.SCHEMA_RECORDED_FAILED"),
    /** A version is not applied but a later one is; {0} = the version, {1} = the file name, {2} = the later version. */
    SCHEMA_OUT_OF_ORDER("error.SCHEMA_OUT_OF_ORDER"),
    /** A version is not applied yet; {0} = the version, {1} = the file name. */
    SCHEMA_PENDING("error.SCHEMA_PENDING"),
    /** A migration failed (its cause is the database failure); {0} = the version, {1} = the file name. */
    SCHEMA_MIGRATION_FAILED("error.SCHEMA_MIGRATION_FAILED"),
    /**
     * A pending migration would drop or orphan rows that the database holds, so it is not applied and nothing is changed;
     * {0} = the version, {1} = the file name, {2} = the data checks that found rows, each as {@code name=rows}, {3} = how many rows in all.
     */
    SCHEMA_DATA_CONFLICT("error.SCHEMA_DATA_CONFLICT"),
    /**
     * The database was last migrated by a release before the one this release upgrades from (it upgrades only from the last
     * release of the previous major version, docs/compatibility.md), so nothing is applied and nothing is changed;
     * {0} = the highest schema version the database has, {1} = the release to upgrade to first, {2} = its schema version.
     */
    SCHEMA_UPGRADE_PATH("error.SCHEMA_UPGRADE_PATH"),
    /**
     * The migrate command of the release this one upgrades from stopped part way: test cases still have the id of an earlier
     * release and no number, so nothing is applied and nothing is changed; {0} = how many such cases there are, {1} = the release
     * whose migrate finishes them.
     */
    SCHEMA_UPGRADE_UNFINISHED("error.SCHEMA_UPGRADE_UNFINISHED"),
    /** A pending schema file adds a project attribute whose name an attribute of the ledger holds; nothing was changed. */
    SCHEMA_ATTRIBUTE_NAME_TAKEN("error.SCHEMA_ATTRIBUTE_NAME_TAKEN"),
    /** The database does not store UTF-8 (the probe of the encoding failed); {0} = what the database reports. */
    SCHEMA_ENCODING_NOT_UTF8("error.SCHEMA_ENCODING_NOT_UTF8"),
    /** The grants cannot be applied to the account. */
    SCHEMA_GRANT_FAILED("error.SCHEMA_GRANT_FAILED"),
    /**
     * The schema is up to date but the account cannot read a table that the grants of the application account include (an
     * upgrade made it again, so its grants went with the old table, or added it, so it has none yet); {0} = the table.
     */
    SCHEMA_TABLE_NOT_GRANTED("error.SCHEMA_TABLE_NOT_GRANTED"),
    /**
     * The configured schema is there but the account of the connection may not use it (the right to use a schema is the
     * operator's step with the tools of the DBMS); {0} = the account, {1} = the schema.
     */
    SCHEMA_NOT_USABLE("error.SCHEMA_NOT_USABLE"),
    /**
     * The account that runs {@code migrate} does not own the database, so it cannot make the schema of the ledger the default schema
     * of the database; nothing was changed. {0} = the account, {1} = the database.
     */
    SCHEMA_DATABASE_NOT_OWNED("error.SCHEMA_DATABASE_NOT_OWNED"),
    /** The default time zone of the JVM is not UTC. */
    JVM_ZONE_NOT_UTC("error.JVM_ZONE_NOT_UTC"),
    /** The session time zone of the database is not UTC; {0} = how far its clock is from the UTC clock. */
    SESSION_ZONE_NOT_UTC("error.SESSION_ZONE_NOT_UTC"),
    /** The session clock of the database cannot be read. */
    SESSION_CLOCK_UNREADABLE("error.SESSION_CLOCK_UNREADABLE"),
    /**
     * The database compares the text of an identifier column without telling case or accents apart (its collation is
     * case- or accent-insensitive), so two different authors or keys would be the same row; {0} = the text that it found equal to
     * a stored one.
     */
    DATABASE_COLLATION_INSENSITIVE("error.DATABASE_COLLATION_INSENSITIVE"),
    /** The product name of the connected database cannot be read from the connection. */
    DATABASE_PRODUCT_UNREADABLE("error.DATABASE_PRODUCT_UNREADABLE"),
    /** The database product is none that the ledger has SQL for; {0} = the product as the connection or the URL names it. */
    DATABASE_PRODUCT_UNSUPPORTED("error.DATABASE_PRODUCT_UNSUPPORTED"),
    /** The configured JDBC URL names another product than the one the connection reports; {0} = configured, {1} = connected. */
    DATABASE_PRODUCT_MISMATCH("error.DATABASE_PRODUCT_MISMATCH"),
    /** The PostgreSQL server is older than the ledger supports; {0} = its version, {1} = the lowest supported major version. */
    DATABASE_VERSION_TOO_OLD("error.DATABASE_VERSION_TOO_OLD"),
    /** A stored attachment fails the check of its tags, end mark, size or hash. */
    ARTIFACT_CORRUPTED("error.ARTIFACT_CORRUPTED"),
    /**
     * The storage path cannot be used for this purpose (design edition 11): it is not a regular file or a folder where one belongs, or
     * it cannot be made owner-only (a file system without POSIX permissions or ACLs such as FAT, or the account of the process is not
     * known). Who else may reach an existing path, its owner and a link are not looked at in the personal edition. Not a disk failure
     * (ARTIFACT_STORAGE_IO_ERROR); {0} = what.
     */
    ARTIFACT_STORAGE_UNSAFE("error.ARTIFACT_STORAGE_UNSAFE"),
    /**
     * There is no usable key for a key id (design edition 11): its key file is missing, is empty or has not the length of a key
     * (256 bits); {0} = the key id (never the key).
     */
    ARTIFACT_KEY_MISSING("error.ARTIFACT_KEY_MISSING"),
    /** The disk could not be read or written (the SSH name of the common table); {0} = the class of the failure. */
    ARTIFACT_STORAGE_IO_ERROR("error.ARTIFACT_STORAGE_IO_ERROR"),
    /**
     * A service is configured with its own port for the actuator ({@code management.server.port} other than {@code server.port}): that
     * listener is not covered by the loopback-only binding, so the start is refused; {0} = the management port, {1} = the server port.
     */
    MANAGEMENT_PORT_SEPARATE("error.MANAGEMENT_PORT_SEPARATE"),
    /**
     * There is no usable OAuth signing key for a key id: its key file lacks a line, does not decode to an Ed25519 key pair,
     * is named for another key, or the key is not loaded; {0} = the key id (never the key).
     */
    OAUTH_SIGNING_KEY_UNUSABLE("error.OAUTH_SIGNING_KEY_UNUSABLE"),
    /**
     * The OAuth key directory or a key file cannot be used: a link, not a directory or a regular file where one belongs, or it
     * cannot be made owner-only; {0} = what.
     */
    OAUTH_KEY_STORAGE_UNSAFE("error.OAUTH_KEY_STORAGE_UNSAFE"),
    /** The OAuth key directory could not be read or written; {0} = the class of the failure. */
    OAUTH_KEY_STORAGE_IO_ERROR("error.OAUTH_KEY_STORAGE_IO_ERROR");

    @Getter
    private final String messageKey;

    @Override
    public ErrorCategory category() {
        return ErrorCategory.INFRASTRUCTURE;
    }
}
