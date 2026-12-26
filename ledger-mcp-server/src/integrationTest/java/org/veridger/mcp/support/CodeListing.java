// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.PropertyResourceBundle;
import java.util.ResourceBundle;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.mcp.tool.ReadOutputs.CodeRow;

/**
 * The common codes of a group as the {@code ledger_codes} tool reports them, and the compact line that the schema of a
 * tool shows for a code: {@code CODE (name_en)} (plus direction for {@code RELATION_KIND}).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class CodeListing {

    /** The codes of the group that the tool lists for the reader, an author with a grant to read some project. */
    public static List<CodeRow> listed(McpSession session, String reader, String group) {
        return session.readItems(session.call("ledger_codes", Args.from(session.mapper(), Calls.Codes.of(group))
                .with("_hostAttestation", reader)), CodeRow.class).items();
    }

    /** The active codes of the group in the order of the schema: by sort order, then by code. */
    public static List<CodeRow> active(McpSession session, String reader, String group) {
        return listed(session, reader, group).stream()
                .filter(row -> "ACTIVE".equals(row.state()))
                .sorted(Comparator.comparingInt(CodeRow::sortOrder).thenComparing(CodeRow::code)).toList();
    }

    /** The compact line of a code in the description of a schema. */
    public static String line(CodeRow row) {
        return row.code() + " (" + row.nameEn() + ")" + directionNote(row);
    }

    /** What a relation kind adds to its line: whether its two ends are ordered; no other group has it. */
    private static String directionNote(CodeRow row) {
        if (!"RELATION_KIND".equals(row.group())) {
            return "";
        }
        return " " + MODEL_TEXTS.getString("GIVEN".equals(row.direction()) ? "catalog.directed" : "catalog.undirected");
    }

    /** The English bundle that the model reads: the note that ends the line of a relation kind is one of its texts. */
    private static final ResourceBundle MODEL_TEXTS = modelTexts();

    private static ResourceBundle modelTexts() {
        try (InputStream stream = CodeListing.class.getResourceAsStream("/messages/mcp.properties")) {
            return new PropertyResourceBundle(Objects.requireNonNull(stream, "/messages/mcp.properties"));
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
    }

    /** The codes of the rows. */
    public static List<String> codes(List<CodeRow> rows) {
        return rows.stream().map(CodeRow::code).toList();
    }
}
