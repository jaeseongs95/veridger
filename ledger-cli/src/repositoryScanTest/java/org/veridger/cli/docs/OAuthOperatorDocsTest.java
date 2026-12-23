// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.core.io.ClassPathResource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.docs.Markdown.Table;

/**
 * ODX-07 to ODX-11: the operator documents of OAuth follow the code: the settings with their defaults, the paths a proxy
 * passes, the redirect URI rule, the guide to connect a remote client and what it says about {@code _hostAttestation}.
 */
@VeridgerKind("UNIT")
class OAuthOperatorDocsTest {

    private static final String MCP_PROPERTIES = "ledger-mcp-server/src/main/java/org/veridger/mcp/config/LedgerMcpProperties.java";
    private static final String ADMIN_PROPERTIES = "ledger-admin-web/src/main/java/org/veridger/admin/console/OAuthUiProperties.java";
    private static final String ENDPOINTS =
            "ledger-mcp-server/src/main/java/org/veridger/mcp/oauth/OAuthEndpointsSecurityConfiguration.java";
    private static final String DEFAULT_VALUE = "@DefaultValue(";
    private static final String CONSTANT_DEFAULT = "\"\" + ";
    private static final Pattern PATH_CONSTANT = Pattern.compile("private static final String \\w+ = \"(/[^\"]+)\";");

    private static String suffix(Language language) {
        return language == Language.KO ? ".ko.md" : ".md";
    }

    /**
     * The components of a record header (between its opening parenthesis and the brace) with their defaults: the value of
     * {@code @DefaultValue("...")}, the value of the constant that {@code @DefaultValue("" + NAME)} names, or {@code null}
     * when the component has none. The header is split at the commas outside string literals and generic brackets, so the
     * reading takes one pass over the header.
     */
    private static Map<String, @Nullable String> components(String source, String header) {
        int start = source.indexOf(header);
        assertThat(start).as("%s in the source", header).isNotNegative();
        String parameters = source.substring(start + header.length(), source.indexOf('{', start)).strip();
        assertThat(parameters).as("the header %s ends with a parenthesis", header).endsWith(")");
        Map<String, @Nullable String> components = new LinkedHashMap<>();
        for (String component : topLevel(parameters.substring(0, parameters.length() - 1))) {
            String declaration = component.strip();
            String name = declaration.substring(declaration.lastIndexOf(' ') + 1);
            assertThat(name).as("the name of the component %s", declaration).matches("[a-z]\\w*");
            components.put(kebab(name), defaultOf(source, declaration));
        }
        return components;
    }

    /** The parts of a component list, split at each comma that is neither in a string literal nor in generic brackets. */
    private static List<String> topLevel(String parameters) {
        List<String> parts = new ArrayList<>();
        boolean quoted = false;
        int depth = 0;
        int from = 0;
        for (int index = 0; index < parameters.length(); index++) {
            char character = parameters.charAt(index);
            if (character == '"') {
                quoted = !quoted;
            } else if (!quoted && character == '<') {
                depth++;
            } else if (!quoted && character == '>') {
                depth--;
            } else if (!quoted && depth == 0 && character == ',') {
                parts.add(parameters.substring(from, index));
                from = index + 1;
            }
        }
        parts.add(parameters.substring(from));
        return parts;
    }

    /** The default of one component, as the documentation must name it, or {@code null} when it has none. */
    private static @Nullable String defaultOf(String source, String component) {
        if (!component.startsWith(DEFAULT_VALUE)) {
            return null;
        }
        String argument = component.substring(DEFAULT_VALUE.length(), component.indexOf(')', component.lastIndexOf('"')));
        if (argument.startsWith(CONSTANT_DEFAULT)) {
            String constant = argument.substring(CONSTANT_DEFAULT.length()).strip();
            String declaration = " " + constant + " = ";
            int at = source.indexOf(declaration);
            assertThat(at).as("the constant %s", constant).isNotNegative();
            String value = source.substring(at + declaration.length(), source.indexOf(';', at)).strip();
            assertThat(value).as("the constant %s is a number", constant).matches("[0-9_]+");
            return value.replace("_", "");
        }
        assertThat(argument).as("the default of %s is a string literal", component).startsWith("\"").endsWith("\"");
        return argument.substring(1, argument.length() - 1);
    }

    private static String kebab(String camel) {
        return camel.replaceAll("([a-z0-9])([A-Z])", "$1-$2").toLowerCase(Locale.ROOT);
    }

    private static Table configuration(Language language) {
        return Markdown.of(Repository.read("docs/installation" + suffix(language))).tables().stream()
                .filter(table -> table.rowOf("ledger.jdbc.url") != null).findFirst().orElseThrow();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6164")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("ODX-07: the configuration table of the installation guide has a row for every component of the OAuth settings "
            + "of the MCP server (ledger.mcp.oauth.*) and of the admin web (ledger.admin.oauth.*), read from the records, that "
            + "names its default as written in the code or says it is required; the removed lifetime setting of the "
            + "authorization code is named nowhere")
    void odx07_everyOAuthSettingIsInTheReference(Language language) {
        Map<String, @Nullable String> settings = new LinkedHashMap<>();
        components(Repository.read(MCP_PROPERTIES), "public record OAuth(")
                .forEach((name, value) -> settings.put("ledger.mcp.oauth." + name, value));
        components(Repository.read(ADMIN_PROPERTIES), "public record OAuthUiProperties(")
                .forEach((name, value) -> settings.put("ledger.admin.oauth." + name, value));
        assertThat(settings).containsKeys("ledger.mcp.oauth.enabled", "ledger.mcp.oauth.public-url",
                "ledger.mcp.oauth.dcr-max-clients", "ledger.mcp.oauth.prune-retention", "ledger.admin.oauth.enabled",
                "ledger.admin.oauth.mcp-resource-url").hasSize(12);
        Table table = configuration(language);
        String required = language == Language.KO ? "필수" : "required";

        settings.forEach((key, value) -> {
            List<String> row = table.rowOf(key);
            assertThat(row).as("the row of %s", key).isNotNull();
            String meaning = Objects.requireNonNull(row).getLast();
            if (value == null) {
                assertThat(meaning).as("%s has no default", key).contains(required);
            } else {
                assertThat(meaning).as("the default of %s", key).containsPattern("\\b" + Pattern.quote(value) + "\\b");
            }
        });
        assertThat(table.firstCellNames().stream().filter(name -> name.contains(".oauth.")))
                .containsExactlyInAnyOrderElementsOf(settings.keySet());
        for (String file : language.guideFiles()) {
            assertThat(Repository.read(file)).as(file).doesNotContain("auth-code-ttl");
        }
        assertThat(Repository.read("docs/remote-mcp-clients" + suffix(language))).doesNotContain("auth-code-ttl");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6165")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("ODX-08: the proxy rules of the installation guide and the guide to connect a remote client name every path "
            + "of the OAuth endpoints of the MCP server (read from its security configuration) and /mcp as paths that pass "
            + "without a user sign-in, and the installation guide no longer keeps /mcp behind the operator's authentication")
    void odx08_proxyRulesNameTheOAuthPaths(Language language) {
        Set<String> paths = new LinkedHashSet<>();
        Matcher matcher = PATH_CONSTANT.matcher(Repository.read(ENDPOINTS));
        while (matcher.find()) {
            paths.add(matcher.group(1).replace("/**", ""));
        }
        assertThat(paths).contains("/oauth/token", "/oauth/register", "/oauth/revoke", "/.well-known/jwks.json",
                "/.well-known/oauth-authorization-server", "/.well-known/oauth-protected-resource");
        paths.add("/mcp");

        String outside = Markdown.of(Repository.read("docs/installation" + suffix(language)))
                .part(language == Language.KO ? "설치" : "Installation").text();
        String reaching = outside.substring(outside.indexOf(language == Language.KO ? "### 밖에서 접근하기"
                : "### Reaching the servers from outside"));
        reaching = reaching.substring(0, reaching.indexOf("\n### ", 4));
        Set<String> spans = Markdown.of(reaching).codeSpans();
        Set<String> guide = Markdown.of(Repository.read("docs/remote-mcp-clients" + suffix(language))).codeSpans();
        assertThat(spans).containsAll(paths);
        assertThat(guide).containsAll(paths);
        assertThat(reaching).doesNotContain("`/mcp` included, stays behind").doesNotContain("`/mcp`를 포함한 다른 모든 경로는");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6166")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("ODX-09: the usage of oauth-client-add states the redirect URI rule of the code (https, or http on 127.0.0.1, "
            + "[::1] or localhost, without a fragment, 1 to 10) and no custom scheme; no document says a custom scheme is "
            + "allowed, and the guide says it is not accepted")
    void odx09_redirectRuleMatchesTheCode(Language language) throws IOException {
        Properties messages = new Properties();
        String bundle = language == Language.KO ? "messages_ko.properties" : "messages.properties";
        try (InputStream stream = new ClassPathResource(bundle).getInputStream()) {
            messages.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
        String usage = messages.getProperty("usage.oauth-client-add");
        // the whole rule in one sentence: how many, https, http on each of the three loopback hosts, and no fragment
        assertThat(usage).contains(language == Language.KO
                ? "리다이렉트 URI는 1~10개이며 각각 https:// 주소 또는 루프백 호스트 127.0.0.1, [::1], localhost의 http 주소이고 "
                        + "프래그먼트가 없어야 합니다"
                : "1 to 10 redirect URIs, each an https:// address or an http address of the loopback hosts 127.0.0.1, [::1] "
                        + "or localhost, without a fragment")
                .doesNotContainIgnoringCase("custom").doesNotContain("커스텀").doesNotContain("사설");

        List<String> documents = new ArrayList<>(language.guideFiles());
        documents.add("docs/remote-mcp-clients" + suffix(language));
        for (String file : documents) {
            assertThat(Repository.read(file)).as(file).doesNotContainIgnoringCase("private custom").doesNotContain("사설 커스텀")
                    .doesNotContain("custom scheme without");
        }
        assertThat(Repository.read("docs/remote-mcp-clients" + suffix(language))).containsPattern(language == Language.KO
                ? "커스텀 URI 스킴은 받지 않습니다" : "custom\\s+URI scheme such as `com.example.app:/callback` is not accepted");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6167")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("ODX-10: the guide to connect a remote client is a how-to linked from the documentation index: it links the "
            + "other language first, has numbered steps each followed by a check, a troubleshooting table that names every "
            + "OAuth key failure and refusal of ledger-cli, and the same code in both languages")
    void odx10_remoteClientGuideIsACompleteHowTo(Language language) {
        String file = "docs/remote-mcp-clients" + suffix(language);
        Markdown guide = Markdown.of(Repository.read(file));
        String other = "remote-mcp-clients" + suffix(language.other());
        assertThat(guide.text().lines().filter(line -> !line.isBlank()).skip(1).findFirst().orElseThrow())
                .contains("(" + other + ")").contains("(guide" + suffix(language) + ")");
        assertThat(language.guide().links()).contains("remote-mcp-clients" + suffix(language));
        assertThat(guide.headings()).filteredOn(heading -> heading.matches("\\d\\. .*")).hasSize(8);
        String check = language == Language.KO ? "**확인:**" : "**Check:**";
        assertThat(guide.text().split(Pattern.quote(check), -1)).hasSizeGreaterThanOrEqualTo(6);
        Table troubleshooting = guide.tables().getLast();
        String table = String.join("\n", troubleshooting.rows().stream().map(row -> String.join("|", row)).toList());
        assertThat(table).contains("`OAUTH_SIGNING_KEY_UNUSABLE`", "`OAUTH_KEY_STORAGE_UNSAFE`", "`OAUTH_KEY_STORAGE_IO_ERROR`",
                "`NO_LIVE_OAUTH_CLIENT`", "`NO_LIVE_OAUTH_GRANT`", "`OAUTH_KEY_ACTIVE`", "`OAUTH_REDIRECT_URI_INVALID`",
                "`insufficient_scope`", "`invalid_grant`", "`temporarily_unavailable`");
        assertThat(guide.codeSpans()).isEqualTo(Markdown.of(Repository.read("docs/remote-mcp-clients"
                + suffix(language.other()))).codeSpans());
        assertThat(guide.fences()).isEqualTo(Markdown.of(Repository.read("docs/remote-mcp-clients"
                + suffix(language.other()))).fences());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6168")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("ODX-11: the concepts, the architecture, the MCP reference and the guide say that an OAuth client sends no "
            + "_hostAttestation and that its writes are bound to its oauth: author and grants; the MCP reference names no "
            + "internal class")
    void odx11_attestationGuidanceCoversOAuth(Language language) {
        String concepts = Repository.read("docs/concepts" + suffix(language));
        String architecture = Repository.read("docs/architecture" + suffix(language));
        String mcp = Repository.read("docs/mcp" + suffix(language));
        String guide = Repository.read("docs/remote-mcp-clients" + suffix(language));
        String noAttestation = language == Language.KO ? "`_hostAttestation`을 보내지 않" : "sends no `_hostAttestation`";
        String doesNotSend = language == Language.KO ? "`_hostAttestation`을 보내지 않습니다" : "does not send `_hostAttestation`";
        assertThat(concepts).contains(noAttestation).contains("`oauth:<name>`");
        assertThat(mcp).contains(noAttestation).doesNotContain("CallerScope");
        assertThat(guide).contains(doesNotSend).contains("`AUTHOR_ID_FORMAT`");
        assertThat(architecture).contains("`oauth:`").contains("OAuth");
    }
}
