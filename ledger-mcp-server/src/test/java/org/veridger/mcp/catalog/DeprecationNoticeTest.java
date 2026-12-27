// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.MessageSourceAccessor;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.rule.Deprecation;
import org.veridger.domain.rule.Deprecation.Kind;
import org.veridger.domain.rule.Deprecations;

/**
 * CMP-20: a deprecated tool or top-level argument gets the notice of the bundle in front of its description, right after the
 * version marker; nothing else changes. The bundle is the one of the server (English for the model, Korean for the people who
 * read the bundles), so the key and its arguments are checked as the server uses them.
 */
@VeridgerKind("UNIT")
class DeprecationNoticeTest {

    private static final Deprecations LIST = new Deprecations(List.of(
            new Deprecation(Kind.TOOL, "ledger_old", "15.1.0", "ledger_new"),
            new Deprecation(Kind.PARAMETER, "ledger_issue_save.oldKey", "15.2.0", "newKey"),
            new Deprecation(Kind.PARAMETER, "ledger_other.oldKey", "15.2.0", "newKey")));

    private static MessageSourceAccessor messages(Locale locale) {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasenames("messages/ledger-errors", "messages/ledger-subjects", "messages/ledger-reasons", "messages/mcp");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        return new MessageSourceAccessor(source, locale);
    }

    private static SchemaDocument input() {
        return SchemaDocument.copyOf(Map.of("type", "object", "properties", Map.of(
                "oldKey", Map.of("type", "string", "description", "The old key."),
                "kept", Map.of("type", "string", "description", "Kept."))));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6644")
    @Test
    @DisplayName("CMP-20 a deprecated tool is described with the marker, then DEPRECATED since, removed in and the replacement, then its description; another tool is not")
    void aDeprecatedToolIsMarked() {
        DescriptionVersions versions = new DescriptionVersions("15.3.0", LIST, messages(Locale.ENGLISH));
        assertThat(versions.stamp("ledger_old", "Saves."))
                .isEqualTo("[Veridger 15.3.0] DEPRECATED since 15.1.0, removed in 16.0.0: use ledger_new instead. Saves.");
        assertThat(versions.stamp("ledger_issue_save", "Saves.")).isEqualTo("[Veridger 15.3.0] Saves.");
        assertThat(new DescriptionVersions("15.3.0", LIST, messages(Locale.of("ko"))).stamp("ledger_old", "x"))
                .contains("15.1.0", "16.0.0", "ledger_new").startsWith("[Veridger 15.3.0] ");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6645")
    @Test
    @DisplayName("CMP-20 a deprecated argument of the tool gets the notice in front of its description; the other arguments and the same argument of another tool do not")
    void aDeprecatedArgumentIsMarked() {
        DescriptionVersions versions = new DescriptionVersions("15.3.0", LIST, messages(Locale.ENGLISH));
        SchemaDocument issue = input();
        versions.markParameters("ledger_issue_save", issue);
        assertThat(issue.description("oldKey"))
                .contains("DEPRECATED since 15.2.0, removed in 16.0.0: use newKey instead. The old key.");
        assertThat(issue.description("kept")).contains("Kept.");

        SchemaDocument spec = input();
        versions.markParameters("ledger_spec_save", spec);
        assertThat(spec.description("oldKey")).contains("The old key.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6646")
    @Test
    @DisplayName("CMP-20 the deprecations of this release are what the server marks: the constructor of the server takes the list of the product")
    void theServerUsesTheListOfTheProduct() {
        DescriptionVersions plain = new DescriptionVersions("15.3.0", Deprecations.PRODUCT, messages(Locale.ENGLISH));
        for (Deprecation entry : Deprecations.PRODUCT.of(Kind.TOOL)) {
            assertThat(plain.stamp(entry.name(), "x")).contains("DEPRECATED since " + entry.since());
        }
        assertThat(plain.stamp("ledger_issue_save", "x")).isEqualTo("[Veridger 15.3.0] x");
    }
}
