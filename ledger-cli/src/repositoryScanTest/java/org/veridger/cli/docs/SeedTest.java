// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.StreamUtils;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.Bundles;
import org.veridger.commandline.InstallDefaults;
import org.veridger.commandline.PackagedSeed;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.seed.SeedBundle;
import org.veridger.seed.SeedCode;
import org.veridger.seed.SeedDigest;
import org.veridger.seed.SeedSources;

/**
 * SET-001 to SET-004 and SET-015: the text source of the seed, the seed the build packed from it, and what the
 * seed and the product SQL must not hold. The sources are read from the repository (the root is passed in by the build).
 */
@VeridgerKind("UNIT")
class SeedTest {

    private static final List<String> CATEGORIES = List.of("ARC", "CON", "DAT", "DENY", "DIAG", "DOC", "EXC", "GATE", "HOST",
            "PKG", "RES", "SEC", "TST", "VND");
    private static final Path SOURCES = Path.of("ledger-seed", "src", "main", "resources", "org", "veridger", "seed");
    /** A word that belongs to a secret, in a name or in a text of the seed. */
    private static final Pattern SECRET_WORD = Pattern.compile("(?i)pass(word|wd)|secret|token|credential|private[ -]?key|api[ -]?key");
    /** A provider, a cloud or a host of an operator's own environment: no name of one belongs in a public product. */
    private static final Pattern ENVIRONMENT_NAME = Pattern.compile("(?i)lightsail|cloudflare|amazon|\\baws\\b|azure|google|ssh-prod|ssh-test");
    private static final Pattern LONG_RANDOM = Pattern.compile("[A-Za-z0-9+/_=-]{32,}");

    /** Linear check for URL-embedded credentials ({@code scheme://user:pass@}) without regex backtracking. */
    private static boolean containsUrlWithCredentials(String text) {
        int pos = 0;
        while ((pos = text.indexOf("://", pos)) >= 0) {
            int schemeStart = pos;
            while (schemeStart > 0 && text.charAt(schemeStart - 1) >= 'a' && text.charAt(schemeStart - 1) <= 'z') {
                schemeStart--;
            }
            if (schemeStart < pos) {
                int authorityStart = pos + 3;
                int colon = -1;
                for (int i = authorityStart; i < text.length(); i++) {
                    char c = text.charAt(i);
                    if (c == '/' || Character.isWhitespace(c)) {
                        break;
                    }
                    if (c == ':' && colon < 0) {
                        colon = i;
                    } else if (c == '@') {
                        if (colon > authorityStart && i > colon + 1) {
                            return true;
                        }
                        break;
                    }
                }
            }
            pos += 3;
        }
        return false;
    }

    /** The seed as the text files of the repository give it. */
    private static SeedBundle repositorySeed() {
        return SeedBundle.ofDirectory(Repository.resolve(SOURCES.toString().replace('\\', '/')));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6207")
    @Test
    @DisplayName("SET-001 the text source has exactly the 14 categories, each with both names and both descriptions, in the format and the limits of the ledger")
    void set001_theTextSource() {
        List<SeedCode> codes = repositorySeed().codes();

        assertThat(codes.stream().map(SeedCode::code)).containsExactlyElementsOf(CATEGORIES);
        for (SeedCode code : codes) {
            // the constructors of the ledger check the format of the code and the length of the texts
            CommonCode ledgerCode = new CommonCode(code.group(), CodeValue.of(code.code()), code.nameKo(),
                    code.nameEn(), code.descriptionKo(), code.descriptionEn(), code.sortOrder(), code.state(),
                    null, AuthorId.OWNER);
            assertThat(ledgerCode.nameKo()).isEqualTo(code.nameKo());
            assertThat(ledgerCode.descriptionEn()).isEqualTo(code.descriptionEn());
            assertThat(code.nameKo()).isNotBlank();
            assertThat(code.nameEn()).isNotBlank();
            assertThat(code.descriptionKo()).isNotBlank();
            assertThat(code.descriptionEn()).isNotBlank();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6208")
    @Test
    @DisplayName("SET-002 the seed packed by the build holds the same codes and texts as the text source, all of them active and in the order of the file")
    void set002_theBundle() {
        List<SeedCode> text = repositorySeed().codes();
        SeedBundle bundle = SeedBundle.packaged();

        assertThat(bundle.codes()).isEqualTo(text);
        assertThat(bundle.codes()).extracting(SeedCode::sortOrder).isSorted();
        assertThat(bundle.codes()).extracting(SeedCode::state).containsOnly(CodeState.ACTIVE);
        assertThat(bundle.codes()).extracting(SeedCode::group).containsOnly(CodeGroup.ISSUE_CATEGORY);
        assertThat(bundle.digest()).isEqualTo(SeedDigest.of(text));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6209")
    @Test
    @DisplayName("SET-003 the seed holds the install defaults and no other name: instance-name, mcp-port, admin-port, in the order of their names as the H2 file of the seed gave them")
    void set003_theInstallDefaults() {
        Map<String, String> defaults = SeedBundle.packaged().installDefaults();

        assertThat(defaults).containsOnlyKeys(InstallDefaults.NAMES.toArray(String[]::new));
        assertThat(defaults).isEqualTo(repositorySeed().installDefaults());
        assertThat(defaults).containsExactly(Map.entry("admin-port", "8865"), Map.entry("instance-name", "veridger"),
                Map.entry("mcp-port", "8765"));
        InstallDefaults typed;
        try (var context = new AnnotationConfigApplicationContext(InstallDefaults.class, PackagedSeed.class)) {
            typed = context.getBean(InstallDefaults.class);
        }
        assertThat(typed.instanceName()).isEqualTo("veridger");
        assertThat(typed.mcpPort()).isEqualTo(8765);
        assertThat(typed.adminPort()).isEqualTo(8865);
    }

    private static List<String> everyText(SeedBundle bundle) {
        List<String> texts = new ArrayList<>(bundle.installDefaults().keySet());
        texts.addAll(bundle.installDefaults().values());
        for (SeedCode code : bundle.codes()) {
            texts.addAll(List.of(code.group().name(), code.code(), code.nameKo(), code.nameEn(), code.descriptionKo(), code.descriptionEn(),
                    code.state().name()));
        }
        return texts;
    }

    /** The packed files as they are, comment lines included: they ship in the jar whether the program reads a line or not. */
    private static List<String> packedFiles() throws IOException {
        List<String> files = new ArrayList<>();
        for (String file : List.of(SeedSources.CATEGORIES, SeedSources.DEFAULTS_FILE)) {
            try (InputStream stream = new ClassPathResource(SeedBundle.RESOURCE_DIRECTORY + file).getInputStream()) {
                files.add(StreamUtils.copyToString(stream, StandardCharsets.UTF_8));
            }
        }
        return files;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6210")
    @Test
    @DisplayName("SET-004 the seed holds no secret and no name of an environment of its own: no secret word, no URL with credentials, no long random value, no provider, cloud or SSH host name")
    void set004_noSecretAndNoEnvironment() throws IOException {
        for (String text : everyText(SeedBundle.packaged())) {
            assertThat(SECRET_WORD.matcher(text).find()).as("secret word in %s", shortened(text)).isFalse();
            assertThat(ENVIRONMENT_NAME.matcher(text).find()).as("environment name in %s", shortened(text)).isFalse();
            assertThat(containsUrlWithCredentials(text)).as("credentials in %s", shortened(text)).isFalse();
        }
        // the comment of the defaults file names the kinds of secret that do not belong there, so the words are looked for in the
        // values the program takes, and the whole files are looked at for what would be a secret or an environment itself
        for (String file : packedFiles()) {
            assertThat(ENVIRONMENT_NAME.matcher(file).find()).as("environment name in %s", shortened(file)).isFalse();
            assertThat(containsUrlWithCredentials(file)).as("credentials in %s", shortened(file)).isFalse();
            assertThat(LONG_RANDOM.matcher(file).find()).as("random value in %s", shortened(file)).isFalse();
        }
        for (String value : SeedBundle.packaged().installDefaults().values()) {
            assertThat(LONG_RANDOM.matcher(value).matches()).as("random value %s", value).isFalse();
        }
        assertThat(SeedBundle.packaged().installDefaults().keySet()).noneMatch(name -> SECRET_WORD.matcher(name).find());
    }

    private static String shortened(String text) {
        return text.length() > 60 ? text.substring(0, 60) + "..." : text;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6211")
    @Test
    @DisplayName("SET-015 the product SQL has no statement that lets an account use a schema and names no DBMS, and the guidance of setup is generic in both languages")
    void set015_noDbmsSpecificSql() {
        List<Path> sql = new ArrayList<>(Repository.files("ledger-database/src/main/resources", ".sql"));
        assertThat(sql).isNotEmpty();
        Pattern schemaUsage = Pattern.compile("(?i)GRANT\\s+USAGE|USAGE\\s+ON\\s+SCHEMA");
        for (Path file : sql) {
            assertThat(schemaUsage.matcher(Repository.read(file)).find()).as(file.toString()).isFalse();
        }
        Pattern dbms = Pattern.compile("(?i)postgres|mysql|mariadb|oracle|sql server|h2|sqlite|db2");
        for (Bundles bundle : Bundles.values()) {
            Properties texts = bundle.load();
            assertThat(dbms.matcher(texts.getProperty("error.APP_ACCOUNT_NO_ACCESS")).find()).as(bundle.name()).isFalse();
            assertThat(schemaUsage.matcher(texts.getProperty("error.APP_ACCOUNT_NO_ACCESS")).find()).as(bundle.name()).isFalse();
        }
    }
}
