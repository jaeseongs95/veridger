// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;

/**
 * The grant template of the application account ({@code db-templates/dml-grants.sql}) read once: its text, which
 * {@link GrantApplier} applies, and the tables it grants, which {@link SchemaVerifier} reads at start. The two take the tables
 * from this one file, so a table that a schema file adds is checked at start as soon as the template grants it, and no second
 * list can forget it.
 *
 * <p>The template holds {@code GRANT <rights> ON <table> TO ${dml_account}} statements and {@code --} comment lines only; a
 * statement of any other form is refused when the template is read, so a table can never be skipped by a parse that does not
 * understand it.
 */
public final class GrantTemplate {

    /** The class path location of the template. */
    public static final String LOCATION = "db-templates/dml-grants.sql";

    /** The one placeholder of the template: the name of the account. */
    static final String PLACEHOLDER = "${dml_account}";

    /** The rights a statement may grant. */
    private static final Set<String> RIGHTS = Set.of("SELECT", "INSERT", "UPDATE", "DELETE", "MAINTAIN");
    private static final Pattern STATEMENT = Pattern.compile("GRANT ([A-Z]+(?:, [A-Z]+)*) "
            + "ON ([a-z][a-z0-9_]{0,29}) TO " + Pattern.quote(PLACEHOLDER));

    private final String text;
    private final List<String> tables;

    private GrantTemplate(String text) {
        this.text = text;
        this.tables = parse(text);
    }

    /** The template packaged with the product. */
    public static GrantTemplate packaged() {
        return read(new ClassPathResource(LOCATION, GrantTemplate.class.getClassLoader()));
    }

    /** The template of a resource; one that cannot be read is an {@link UncheckedIOException}. */
    static GrantTemplate read(Resource resource) {
        try {
            return of(resource.getContentAsString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("the grant template " + LOCATION + " cannot be read", e);
        }
    }

    /**
     * A template of the given text.
     *
     * @throws IllegalStateException when a statement is not a plain grant to the placeholder account
     */
    static GrantTemplate of(String text) {
        return new GrantTemplate(text);
    }

    /** The text of the template with the account name in the place of the placeholder. */
    String textFor(String account) {
        return text.replace(PLACEHOLDER, account);
    }

    /** The tables the template grants, each once, in the order of the template. */
    public List<String> tables() {
        return tables;
    }

    private static List<String> parse(String text) {
        List<String> kept = new ArrayList<>();
        for (String line : text.split("\\R")) {
            if (!line.strip().startsWith("--")) {
                kept.add(line);
            }
        }
        Set<String> tables = new LinkedHashSet<>();
        for (String statement : String.join("\n", kept).split(";")) {
            if (statement.isBlank()) {
                continue;
            }
            Matcher grant = STATEMENT.matcher(statement.strip());
            if (!grant.matches() || !RIGHTS.containsAll(List.of(grant.group(1).split(", ")))) {
                throw new IllegalStateException("the grant template " + LOCATION + " holds a statement that is no plain grant: "
                        + statement.strip());
            }
            tables.add(grant.group(2));
        }
        if (tables.isEmpty()) {
            throw new IllegalStateException("the grant template " + LOCATION + " grants no table");
        }
        return List.copyOf(tables);
    }
}
