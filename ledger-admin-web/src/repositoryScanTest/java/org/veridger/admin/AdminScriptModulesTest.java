// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The shape of the scripts of the admin pages: the pages load one module tree (static/js/admin, entry main.js) beside the
 * vendored grid library and the theme script that must run before the first paint; every helper is defined in one module
 * and imported where it is used; the scripts build the addresses of the application from its base path, never from the root.
 */
@VeridgerKind("UNIT")
class AdminScriptModulesTest {

    private static final Path RESOURCES = Path.of("src", "main", "resources");
    private static final Path JS_DIR = RESOURCES.resolve(Path.of("static", "js"));
    private static final Path MODULES = JS_DIR.resolve("admin");
    private static final Path TEMPLATES = RESOURCES.resolve("templates");

    private static final Pattern TOP_LEVEL_FUNCTION = Pattern.compile(
            "^(?:export\\s+)?(?:async\\s+)?function\\s+([A-Za-z_$][\\w$]*)|^(?:export\\s+)?const\\s+([A-Za-z_$][\\w$]*)\\s*=\\s*(?:async\\s*)?\\(",
            Pattern.MULTILINE);
    /** A script tag of a template; group 1 is the address after th:src, the only form the templates may use. */
    private static final Pattern SCRIPT_TAG = Pattern.compile("<script\\b[^>]*?(?<![\\w:-])(?:th:)?src=\"([^\"]+)\"[^>]*>");
    private static final Pattern ROOT_PATH_LITERAL = Pattern.compile("[\"'`]/(?:webauthn|reauth|login|logout|passkeys)\\b");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7039")
    @Test
    @DisplayName("each function of the admin scripts is defined in exactly one module (toast, scroll lock, safe links and the others are shared, not copied)")
    void everyHelperIsDefinedOnce() throws IOException {
        Map<String, List<String>> definitions = new LinkedHashMap<>();
        for (Path module : modules()) {
            Matcher matcher = TOP_LEVEL_FUNCTION.matcher(read(module));
            while (matcher.find()) {
                String name = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
                definitions.computeIfAbsent(name, _ -> new ArrayList<>()).add(module.getFileName().toString());
            }
        }
        assertThat(definitions).as("functions of the module tree").containsKeys("showToast", "syncScrollLock",
                "isSafeInternalHref", "appUrl");
        Map<String, List<String>> repeated = new LinkedHashMap<>();
        definitions.forEach((name, files) -> {
            if (files.size() > 1) {
                repeated.put(name, files);
            }
        });
        assertThat(repeated).as("functions defined in more than one module").isEmpty();
        assertThat(definitions.get("showToast")).containsExactly("dom.js");
        assertThat(definitions.get("syncScrollLock")).containsExactly("dom.js");
        assertThat(definitions.get("isSafeInternalHref")).containsExactly("dom.js");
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7042")
    @Test
    @DisplayName("the stored JSON of a page is read in one place (dom.js parseJsonObject), and the end of a Korean IME "
            + "composition of a field is followed in one place (dom.js onSettledInput): no module keeps a copy of its own")
    void jsonAndCompositionAreReadInOnePlace() throws IOException {
        List<String> jsonParsers = new ArrayList<>();
        List<String> compositionWatchers = new ArrayList<>();
        for (Path module : modules()) {
            String source = read(module);
            String name = module.getFileName().toString();
            if (source.contains("JSON.parse(")) {
                jsonParsers.add(name);
            }
            if (source.contains("\"compositionend\"")) {
                compositionWatchers.add(name);
            }
        }
        assertThat(jsonParsers).containsExactly("dom.js");
        // modal.js follows the composition of the whole page (the Enter and Escape guards), dom.js that of one field
        assertThat(compositionWatchers).containsExactlyInAnyOrder("dom.js", "modal.js");
    }

    private static String read(Path path) throws IOException {
        return Files.readString(path, StandardCharsets.UTF_8);
    }
}
