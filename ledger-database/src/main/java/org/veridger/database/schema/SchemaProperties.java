// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Schema settings ({@code ledger.schema.*}). A value that does not bind or validate stops the startup.
 *
 * @param location   resource prefix that holds the {@code V{n}__{name}.sql} files
 * @param requireUtc fail startup when the JVM zone or the database session zone is not UTC
 * @param name       the schema that holds the tables, {@value #DEFAULT_NAME} unless set. The migrator creates it when it is
 *                   missing and makes it the default schema of the database; every connection of the application uses it.
 *                   The shared schema {@code public} and the names that PostgreSQL keeps for itself ({@code pg_...}) are
 *                   refused: the tables of the ledger never sit beside the objects of other programs
 */
@Validated
@ConfigurationProperties(prefix = "ledger.schema")
public record SchemaProperties(
        @NotBlank String location,
        boolean requireUtc,
        @NotBlank @Pattern(regexp = SchemaProperties.NAME_PATTERN) String name) {

    /** The binding always gives a name (the default when none is set); code that builds the settings by hand has to give one too. */
    public SchemaProperties(@DefaultValue(DEFAULT_LOCATION) String location, @DefaultValue("true") boolean requireUtc,
            @DefaultValue(DEFAULT_NAME) @Nullable String name) {
        this.location = location;
        this.requireUtc = requireUtc;
        this.name = Objects.requireNonNull(name, "name");
    }

    /** The default of the binding; code that builds the settings by hand passes it on explicitly. */
    public static final String DEFAULT_LOCATION = "classpath:db/";

    /** The schema of the ledger when none is set. */
    public static final String DEFAULT_NAME = "ledger";

    /** An unquoted lower case identifier of at most 30 characters that is neither {@code public} nor a {@code pg_} name. */
    public static final String NAME_PATTERN = "(?!public$)(?!information_schema$)(?!pg_)[a-z][a-z0-9_]{0,29}";
}
