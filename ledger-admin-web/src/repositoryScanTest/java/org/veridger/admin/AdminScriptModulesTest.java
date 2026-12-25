// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The shape of the scripts of the admin pages: the pages load one module tree (static/js/admin, entry main.js) beside the
 * vendored grid library and the theme script that must run before the first paint; the check of safe links is
 * defined in one module; the scripts build the addresses of the application from its base path, never from the root.
 */
@VeridgerKind("UNIT")
class AdminScriptModulesTest {

    private static final Path RESOURCES = Path.of("src", "main", "resources");
    private static final Path JS_DIR = RESOURCES.resolve(Path.of("static", "js"));
    private static final Path MODULES = JS_DIR.resolve("admin");
    private static final Path TEMPLATES = RESOURCES.resolve("templates");

    private static final Pattern SAFE_LINK_DEFINITION = Pattern.compile(
            "\\bfunction\\s+isSafeInternalHref\\b|\\bisSafeInternalHref\\s*=(?!=)");
    /** A script tag of a template; group 1 is the address after th:src, the only form the templates may use. */
    private static final Pattern SCRIPT_TAG = Pattern.compile("<script\\b[^>]*?(?<![\\w:-])(?:th:)?src=\"([^\"]+)\"[^>]*>");
    private static final Pattern ROOT_PATH_LITERAL = Pattern.compile("[\"'`]/(?:webauthn|reauth|login|logout|passkeys)\\b");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7039")
    @Test
    @DisplayName("the check that a link stays in the application (isSafeInternalHref) is defined in one module only: a copy of it "
            + "would keep a hole that is closed in the other")
    void theCheckOfSafeLinksIsDefinedOnce() throws IOException {
        List<String> definedIn = new ArrayList<>();
        for (Path module : modules()) {
            SAFE_LINK_DEFINITION.matcher(read(module)).results().forEach(_ -> definedIn.add(module.getFileName().toString()));
        }
        assertThat(definedIn).containsExactly("dom.js");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7040")
    @Test
    @DisplayName("the scripts of the admin pages are the theme script, the vendored grid library and the module tree; no other script file exists or is loaded")
    void pagesLoadTheModuleTree() throws IOException {
        List<String> files = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(JS_DIR)) {
            for (Path path : paths.filter(Files::isRegularFile).sorted().toList()) {
                if (!path.startsWith(MODULES) && !path.startsWith(JS_DIR.resolve("vendor"))) {
                    files.add(JS_DIR.relativize(path).toString());
                }
            }
        }
        assertThat(files).as("script files outside the module tree and vendor").containsExactly("theme-init.js");
        assertThat(MODULES.resolve("main.js")).exists();

        List<String> loaded = new ArrayList<>();
        try (Stream<Path> paths = Files.list(TEMPLATES)) {
            for (Path template : paths.filter(path -> path.toString().endsWith(".html")).sorted().toList()) {
                Matcher matcher = SCRIPT_TAG.matcher(read(template));
                while (matcher.find()) {
                    String src = matcher.group(1);
                    loaded.add(src.substring(src.lastIndexOf("/js/") + 1).replace("}", "").replace("'", ""));
                }
            }
        }
        assertThat(loaded).as("scripts the templates load").isNotEmpty()
                .allMatch(src -> "js/theme-init.js".equals(src) || "js/vendor/tabulator.min.js".equals(src)
                        || "js/admin/main.js".equals(src));
        String fragments = read(TEMPLATES.resolve("fragments.html"));
        assertThat(fragments).contains("<script type=\"module\" th:src=\"@{/js/admin/main.js}\"></script>")
                .contains("<meta name=\"veridger-base\" th:content=\"@{/}\">")
                .doesNotContain("admin-ui.js", "admin-grid.js", "admin-shell.js", "admin-navigation.js", "/js/passkey.js",
                        "/js/local-time.js");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7041")
    @Test
    @DisplayName("no admin script writes an address of the application from the root: they resolve it against the base path the page states")
    void scriptsResolveAddressesAgainstTheBasePath() throws IOException {
        List<String> rooted = new ArrayList<>();
        for (Path module : modules()) {
            Matcher matcher = ROOT_PATH_LITERAL.matcher(read(module));
            while (matcher.find()) {
                rooted.add(module.getFileName() + ": " + matcher.group());
            }
        }
        assertThat(rooted).as("addresses written from the root").isEmpty();
        String passkey = read(MODULES.resolve("passkey.js"));
        assertThat(passkey).contains("appUrl(path)", "assertion(\"webauthn/authenticate/options\")",
                "post(\"webauthn/register/options\")", "assertion(\"reauth/passkey/options\")");
    }

    private static List<Path> modules() throws IOException {
        try (Stream<Path> paths = Files.walk(MODULES)) {
            List<Path> modules = paths.filter(path -> path.toString().endsWith(".js")).sorted().toList();
            assertThat(modules).as("modules under " + MODULES).isNotEmpty();
            return modules;
        }
    }

    private static String read(Path path) throws IOException {
        return Files.readString(path, StandardCharsets.UTF_8);
    }
}
