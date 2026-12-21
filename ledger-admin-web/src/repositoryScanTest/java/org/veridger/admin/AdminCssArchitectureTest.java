// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Static architecture checks for the six-layer admin stylesheet, design tokens, light/dark WCAG 2.2 AA contrast ratios,
 * responsive breakpoint allow-list, single JS breakpoint boundary, and template-to-CSS class coverage.
 */
class AdminCssArchitectureTest {

    private static final Path RESOURCES = Path.of("src", "main", "resources");
    private static final Path CSS_DIR = RESOURCES.resolve(Path.of("static", "css"));
    private static final Path JS_DIR = RESOURCES.resolve(Path.of("static", "js"));
    private static final Path TEMPLATES_DIR = RESOURCES.resolve("templates");

    /**
     * The main sources whose values a page can put after {@code badge-} or {@code status-} (a template builds
     * {@code 'badge badge-' + state}): the constants of their enums and their quoted tokens.
     */
    private static final List<Path> TOKEN_SOURCES = List.of(
            Path.of("..", "ledger-domain", "src", "main", "java"),
            Path.of("..", "ledger-application", "src", "main", "java"),
            Path.of("src", "main", "java"),
            TEMPLATES_DIR,
            JS_DIR.resolve("admin"));
    private static final Set<String> DYNAMIC_PREFIXES = Set.of("badge-", "status-");
    private static final Pattern SOURCE_COMMENT = Pattern.compile("/\\*(?s:.*?)\\*/|(?m)^\\s*//.*$");
    private static final Pattern ENUM_BODY = Pattern.compile("\\benum\\s+\\w+[^{;]*\\{([^;}]*)");
    private static final Pattern ENUM_CONSTANT = Pattern.compile("(?:^|,)\\s*([A-Z][A-Z0-9_]*)\\b");
    private static final Pattern QUOTED_TOKEN = Pattern.compile("[\"']([A-Za-z][A-Za-z0-9_]*)[\"']");

    private static final List<String> LAYER_FILES = List.of(
            "tokens.css", "base.css", "layout.css", "components.css", "pages.css", "utilities.css");
    private static final Set<String> ALLOWED_WIDTH_MEDIA = Set.of(
            "(min-width: 37.5rem)", "(min-width: 52.5rem)", "(min-width: 75rem)", "(min-width: 100rem)");
    private static final Set<Integer> ALLOWED_FONT_WEIGHTS = Set.of(400, 500, 600, 700);

    private static final Pattern CSS_COMMENT = Pattern.compile("/\\*(?s:.*?)\\*/");
    private static final Pattern WIDTH_CLAUSE = Pattern.compile("\\((?:min|max)?-?width\\s*:[^)]+\\)");
    private static final Pattern MATCH_MEDIA = Pattern.compile("matchMedia\\s*\\(\\s*[\"']([^\"']+)[\"']\\s*\\)");
    private static final Pattern RGBA = Pattern.compile(
            "rgba?\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)(?:\\s*,\\s*([0-9.]+))?\\s*\\)");
    private static final Pattern FONT_SIZE_PX = Pattern.compile("font-size\\s*:\\s*([0-9.]+)px");
    private static final Pattern FONT_SIZE_REM = Pattern.compile("font-size\\s*:\\s*([0-9.]+)rem");
    private static final Pattern FONT_WEIGHT_NUM = Pattern.compile("font-weight\\s*:\\s*(\\d{3})\\b");
    private static final Pattern CSS_CLASS_DECL = Pattern.compile("\\.([a-zA-Z_][a-zA-Z0-9_-]*)");
    private static final Pattern HTML_CLASS_ATTR = Pattern.compile("(?<![:\\-])\\bclass=\"([^\"]+)\"");
    private static final Pattern TH_CLASS_EXPR = Pattern.compile("th:class(?:append)?=\"([^\"]+)\"");
    private static final Pattern TH_COMPARISON = Pattern.compile("[!=]=\\s*'[^']*'");
    private static final Pattern TH_DYNAMIC_SUFFIX = Pattern.compile(
            "'([^']*?)(?:badge|status)-'\\s*\\+.*$");
    private static final Pattern SINGLE_QUOTED = Pattern.compile("'([^']*)'");
    private static final Pattern JS_CLASS_NAME = Pattern.compile("\\bclassName\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern JS_CLASS_LIST = Pattern.compile(
            "classList\\.(?:add|remove|toggle|contains)\\(([^)]+)\\)");
    private static final Pattern JS_SELECTOR = Pattern.compile(
            "(?:querySelector(?:All)?|closest|matches)\\(\\s*\"([^\"]+)\"\\s*\\)");
    private static final Pattern JS_STRING = Pattern.compile("\"([^\"]+)\"");
    private static final Pattern TABULATOR_CLASS_TOKEN = Pattern.compile(
            "(?<![a-zA-Z0-9_-])(tabulator(?:-[a-zA-Z0-9_-]+)?)(?![a-zA-Z0-9_-])");

    @Test
    @DisplayName("the admin stylesheet is split into the six ordered @layer files and admin.css no longer exists")
    void sixLayerStylesheetsExistInOrder() throws IOException {
        assertThat(CSS_DIR.resolve("admin.css")).doesNotExist();
        List<String> actualCssFiles;
        try (Stream<Path> files = Files.list(CSS_DIR)) {
            actualCssFiles = files.filter(Files::isRegularFile)
                    .map(path -> path.getFileName().toString())
                    .sorted()
                    .toList();
        }
        assertThat(actualCssFiles).containsExactlyInAnyOrderElementsOf(LAYER_FILES);

        String tokens = stripComments(read(CSS_DIR.resolve("tokens.css")));
        assertThat(tokens).contains("@layer tokens, base, layout, components, pages, utilities;");

        for (String name : LAYER_FILES) {
            String layer = name.substring(0, name.length() - ".css".length());
            String css = stripComments(read(CSS_DIR.resolve(name)));
            assertThat(css).as(name).contains("@layer " + layer + " {");
        }
    }

    @Test
    @DisplayName("fragments.html loads theme-init.js synchronously before the six CSS files in exact layer order")
    void fragmentsLoadsThemeInitAndSixCssFilesInOrder() throws IOException {
        String head = read(TEMPLATES_DIR.resolve("fragments.html"));
        assertThat(head).contains("viewport-fit=cover");

        int themeInit = head.indexOf("<script th:src=\"@{/js/theme-init.js}\"></script>");
        assertThat(themeInit).as("synchronous theme-init.js without defer").isGreaterThanOrEqualTo(0);

        int previous = themeInit;
        for (String file : LAYER_FILES) {
            String link = "th:href=\"@{/css/" + file + "}\"";
            int index = head.indexOf(link);
            assertThat(index).as(link + " in fragments.html").isGreaterThan(previous);
            previous = index;
        }
        assertThat(head).doesNotContain("/css/admin.css");
    }

    @Test
    @DisplayName("sidebar organizes existing routes into five groups without /codes (direct /codes URL stays active) and bottom nav exposes five compact tabs")
    void navigationGroupsAndBottomTabsPreserveRoutes() throws IOException {
        String fragments = read(TEMPLATES_DIR.resolve("fragments.html"));
        for (String groupKey : List.of("nav.group.work", "nav.group.quality", "nav.group.records",
                "nav.group.management", "nav.group.system")) {
            assertThat(fragments).as("sidebar group " + groupKey).contains("#{" + groupKey + "}");
        }
        for (String route : List.of("@{/}", "@{/issues}", "@{/specs}", "@{/tasks}", "@{/milestones}",
                "@{/criteria}", "@{/verifications}", "@{/deliverables}", "@{/adrs}", "@{/history}",
                "@{/projects}", "@{/rule-sets}", "@{/grants}", "@{/oauth}",
                "@{/attachments}", "@{/driver}", "@{/passkeys}", "@{/sessions}", "@{/updates}")) {
            assertThat(fragments).as("sidebar route " + route).contains(route);
        }
        assertThat(fragments).as("/codes removed from sidebar navigation").doesNotContain("@{/codes}");
        int bottomNavStart = fragments.indexOf("id=\"bottom-nav\"");
        assertThat(bottomNavStart).as("compact bottom-nav").isGreaterThan(0);
        int bottomNavEnd = fragments.indexOf("</nav>", bottomNavStart);
        String bottomNav = fragments.substring(bottomNavStart, bottomNavEnd);
        assertThat(bottomNav).contains("@{/}").contains("@{/issues}").contains("@{/tasks}")
                .contains("@{/verifications}").contains("id=\"bottom-nav-menu\"");
    }

    @Test
    @DisplayName("width @media queries use only the four mobile-first min-width breakpoints and pages.css has none")
    void widthMediaQueriesFollowAllowListAndPagesHasNone() throws IOException {
        List<String> violations = new ArrayList<>();
        for (String name : LAYER_FILES) {
            String css = stripComments(read(CSS_DIR.resolve(name)));
            for (String rawPrelude : extractMediaPreludes(css)) {
                String prelude = rawPrelude.replaceAll("\\s+", " ");
                Matcher widthClause = WIDTH_CLAUSE.matcher(prelude);
                while (widthClause.find()) {
                    String clause = widthClause.group().replaceAll("\\s+", " ");
                    if ("pages.css".equals(name)) {
                        violations.add(name + ": width @media forbidden (" + prelude + ")");
                    } else if (!ALLOWED_WIDTH_MEDIA.contains(clause)) {
                        violations.add(name + ": disallowed width @media (" + clause + ")");
                    }
                }
            }
        }
        assertThat(violations).isEmpty();
    }

    @Test
    @DisplayName("JavaScript has exactly one width matchMedia boundary: (min-width: 75rem) in admin/shell.js and zero innerWidth breakpoints")
    void jsUsesSingleWidthMatchMediaBoundary() throws IOException {
        List<String> widthQueries = new ArrayList<>();
        List<String> innerWidthChecks = new ArrayList<>();
        Pattern innerWidthCompare = Pattern.compile("\\binnerWidth\\s*(?:<=|>=|<|>|===|!==|==|!=)");
        for (Path file : appScripts()) {
            String name = JS_DIR.relativize(file).toString().replace('\\', '/');
            String js = read(file);
            Matcher matcher = MATCH_MEDIA.matcher(js);
            while (matcher.find()) {
                String query = matcher.group(1).strip();
                if (query.contains("width")) {
                    widthQueries.add(name + ":" + query);
                }
            }
            if (innerWidthCompare.matcher(js).find()) {
                innerWidthChecks.add(name);
            }
        }
        assertThat(widthQueries).containsExactly("admin/shell.js:(min-width: 75rem)");
        assertThat(innerWidthChecks).as("JS files must share the matchMedia of admin/shell.js instead of innerWidth comparisons")
                .isEmpty();
    }

    @Test
    @DisplayName("tokens.css defines dark theme tokens once under :root[data-theme=\"dark\"] without media duplication")
    void darkTokensDefinedOnce() throws IOException {
        String tokens = stripComments(read(CSS_DIR.resolve("tokens.css")));
        assertThat(tokens).doesNotContain("prefers-color-scheme");

        int first = tokens.indexOf(":root[data-theme=\"dark\"]");
        assertThat(first).isGreaterThan(0);
        int second = tokens.indexOf(":root[data-theme=\"dark\"]", first + 1);
        assertThat(second).as("single dark token block").isEqualTo(-1);
    }

    @Test
    @DisplayName("all light and dark design token pairs satisfy WCAG 2.2 AA contrast (>= 4.5:1 text, >= 3.0:1 UI)")
    void lightAndDarkTokenContrastMeetsWcagAa() throws IOException {
        String tokens = stripComments(read(CSS_DIR.resolve("tokens.css")));
        Map<String, String> light = parseBlockTokens(tokens, ":root {");
        Map<String, String> dark = new LinkedHashMap<>(light);
        dark.putAll(parseBlockTokens(tokens, ":root[data-theme=\"dark\"] {"));

        List<String> failures = new ArrayList<>();
        verifyThemeContrast("light", light, failures);
        verifyThemeContrast("dark", dark, failures);
        assertThat(failures).isEmpty();
    }

    @Test
    @DisplayName("CSS obeys typography, viewport-unit, and non-matrix table min-width invariants")
    void cssTypographyViewportAndTableInvariants() throws IOException {
        String base = stripComments(read(CSS_DIR.resolve("base.css")));
        assertThat(base).containsPattern("html\\s*\\{[^}]*font-size\\s*:\\s*100%");

        List<String> failures = new ArrayList<>();
        for (String name : LAYER_FILES) {
            String css = stripComments(read(CSS_DIR.resolve(name)));
            if (css.contains("100vw")) {
                failures.add(name + ": uses 100vw");
            }
            Matcher px = FONT_SIZE_PX.matcher(css);
            while (px.find()) {
                double value = Double.parseDouble(px.group(1));
                if (value < 12.0) {
                    failures.add(name + ": font-size below 12px (" + value + "px)");
                }
            }
            Matcher rem = FONT_SIZE_REM.matcher(css);
            while (rem.find()) {
                double value = Double.parseDouble(rem.group(1));
                if (value < 0.75) {
                    failures.add(name + ": font-size below 0.75rem (" + value + "rem)");
                }
            }
            Matcher weight = FONT_WEIGHT_NUM.matcher(css);
            while (weight.find()) {
                int value = Integer.parseInt(weight.group(1));
                if (!ALLOWED_FONT_WEIGHTS.contains(value)) {
                    failures.add(name + ": disallowed font-weight " + value);
                }
            }
        }

        // Only matrix tables (.grant-matrix / .table-wrap--matrix) may declare a min-width on tables.
        String components = stripComments(read(CSS_DIR.resolve("components.css")));
        assertThat(components).doesNotContainPattern("table\\.adaptive-table\\s*\\{[^}]*min-width");
        assertThat(components).doesNotContainPattern("\\.table-wrap\\s*>\\s*table\\s*\\{[^}]*min-width");
        assertThat(failures).isEmpty();
    }

    @Test
    @DisplayName("every CSS class used by templates or scripts is defined, and no defined CSS class is unused")
    void templateAndScriptClassesMatchStylesheets() throws IOException {
        Set<String> defined = new TreeSet<>();
        for (String name : LAYER_FILES) {
            String css = stripComments(read(CSS_DIR.resolve(name)));
            String withoutValues = css.replaceAll(":[^;{}]+;", ";");
            Matcher decl = CSS_CLASS_DECL.matcher(withoutValues);
            while (decl.find()) {
                String cls = decl.group(1);
                if (!"5rem".equals(cls) && !cls.matches("\\d.*")) {
                    defined.add(cls);
                }
            }
        }

        Set<String> used = new TreeSet<>();
        try (Stream<Path> templates = Files.list(TEMPLATES_DIR)) {
            for (Path file : templates.filter(path -> path.toString().endsWith(".html")).toList()) {
                String html = read(file);
                Matcher staticClasses = HTML_CLASS_ATTR.matcher(html);
                while (staticClasses.find()) {
                    addTokens(used, staticClasses.group(1));
                }
                Matcher dynamicClasses = TH_CLASS_EXPR.matcher(html);
                while (dynamicClasses.find()) {
                    String expr = TH_COMPARISON.matcher(dynamicClasses.group(1)).replaceAll("");
                    expr = TH_DYNAMIC_SUFFIX.matcher(expr).replaceAll("'$1'");
                    Matcher quoted = SINGLE_QUOTED.matcher(expr);
                    while (quoted.find()) {
                        addTokens(used, quoted.group(1));
                    }
                }
            }
        }
        for (Path file : appScripts()) {
            String js = read(file);
            Matcher className = JS_CLASS_NAME.matcher(js);
            while (className.find()) {
                addTokens(used, className.group(1));
            }
            Matcher classList = JS_CLASS_LIST.matcher(js);
            while (classList.find()) {
                Matcher quoted = JS_STRING.matcher(classList.group(1));
                while (quoted.find()) {
                    addTokens(used, quoted.group(1));
                }
            }
            Matcher selector = JS_SELECTOR.matcher(js);
            while (selector.find()) {
                Matcher cls = CSS_CLASS_DECL.matcher(selector.group(1));
                while (cls.find()) {
                    used.add(cls.group(1));
                }
            }
        }
        Set<String> tabulatorClasses = extractTabulatorClasses(JS_DIR.resolve("vendor").resolve("tabulator.min.js"));
        assertThat(tabulatorClasses).as("Tabulator classes extracted from vendor/tabulator.min.js").isNotEmpty();

        // Classes emitted programmatically by SafeMarkdown.java (GFM table wrapper and alignment classes).
        String safeMarkdownSource = read(Path.of("src", "main", "java", "org", "veridger", "admin", "console",
                "SafeMarkdown.java"));
        Matcher mdClassMatcher = Pattern.compile("\"(md-[a-z0-9-]+)\"").matcher(safeMarkdownSource);
        while (mdClassMatcher.find()) {
            used.add(mdClassMatcher.group(1));
        }

        Set<String> undefined = new TreeSet<>(used);
        undefined.removeAll(defined);

        Set<String> unused = unusedClasses(defined, used, tabulatorClasses);

        assertThat(undefined).as("classes used in templates/JS without CSS definition").isEmpty();
        assertThat(unused).as("CSS classes unused by templates/JS").isEmpty();

    }

    @Test
    @DisplayName("every style sheet but the tokens takes its colors, shadows and scrims from the design tokens: no hex color "
            + "and no rgb() or hsl() value of its own, so that the dark theme changes them too")
    void onlyTheTokensHoldColors() throws IOException {
        Pattern color = Pattern.compile("#[0-9a-fA-F]{3,8}\\b|\\b(?:rgba?|hsla?)\\(");
        List<String> hardcodedColors = new ArrayList<>();
        for (String name : LAYER_FILES.subList(1, LAYER_FILES.size())) {
            String css = stripComments(read(CSS_DIR.resolve(name)));
            Matcher m = color.matcher(css);
            while (m.find()) {
                int lineStart = css.lastIndexOf('\n', m.start()) + 1;
                int lineEnd = css.indexOf('\n', m.start());
                hardcodedColors.add(name + ": " + css.substring(lineStart, lineEnd < 0 ? css.length() : lineEnd).strip());
            }
        }
        assertThat(hardcodedColors).isEmpty();
    }

    private static Set<String> extractTabulatorClasses(Path vendorBundle) throws IOException {
        String source = read(vendorBundle);
        Set<String> classes = new TreeSet<>();
        Matcher matcher = TABULATOR_CLASS_TOKEN.matcher(source);
        while (matcher.find()) {
            classes.add(matcher.group(1));
        }
        return classes;
    }

    @Test
    @DisplayName("a style for the current item of a class (aria-current, the forced-colors one included) names the value "
            + "the templates give that class: a style for \"page\" on items marked \"true\" never applies")
    void currentItemStylesNameTheValueTheTemplatesUse() throws IOException {
        Pattern currentStyle = Pattern.compile("\\.([a-zA-Z0-9_-]+)\\[aria-current=\"([a-z]+)\"]");
        Pattern tag = Pattern.compile("<[a-z]+\\b[^>]*>", Pattern.DOTALL);
        List<String> templateTags = new ArrayList<>();
        try (Stream<Path> templates = Files.list(TEMPLATES_DIR)) {
            for (Path file : templates.filter(path -> path.toString().endsWith(".html")).toList()) {
                tag.matcher(read(file)).results().forEach(found -> templateTags.add(found.group()));
            }
        }
        Set<String> styles = new TreeSet<>();
        for (String name : LAYER_FILES) {
            currentStyle.matcher(stripComments(read(CSS_DIR.resolve(name)))).results()
                    .forEach(found -> styles.add(found.group(1) + "=" + found.group(2)));
        }
        assertThat(styles).as("styles of current items").contains("count-pill=true", "tab-btn=page");
        List<String> neverApplied = new ArrayList<>();
        for (String style : styles) {
            String cls = style.substring(0, style.indexOf('='));
            String value = style.substring(style.indexOf('=') + 1);
            Pattern hasClass = Pattern.compile("class=\"[^\"]*(?<![\\w-])" + Pattern.quote(cls) + "(?![\\w-])");
            boolean marked = templateTags.stream().anyMatch(t -> hasClass.matcher(t).find()
                    && (t.contains("aria-current=\"" + value + "\"") || t.matches("(?s).*aria-current=[^\"]*'" + value + "'.*")));
            if (!marked) {
                neverApplied.add("." + cls + "[aria-current=\"" + value + "\"]");
            }
        }
        assertThat(neverApplied).isEmpty();
    }

    /** The classes the style sheets define that no template or script uses, beside the badges of states and the grid. */
    private static Set<String> unusedClasses(Set<String> defined, Set<String> used, Set<String> tabulatorClasses)
            throws IOException {
        Set<String> producible = producibleTokens();
        assertThat(producible).as("values the sources can produce").contains("OPEN", "VERIFIED", "passed", "UP");
        Set<String> unused = new TreeSet<>();
        for (String cls : defined) {
            if (!used.contains(cls) && !tabulatorClasses.contains(cls) && !isProducibleState(cls, producible)) {
                unused.add(cls);
            }
        }
        return unused;
    }

    /** Whether {@code cls} is the class of a state ({@code badge-} or {@code status-} and a value the sources produce). */
    private static boolean isProducibleState(String cls, Set<String> producible) {
        return DYNAMIC_PREFIXES.stream().anyMatch(prefix -> cls.startsWith(prefix)
                && producible.contains(cls.substring(prefix.length())));
    }

    /** The constants of the enums and the quoted tokens of {@link #TOKEN_SOURCES}, without their comments. */
    private static Set<String> producibleTokens() throws IOException {
        Set<String> tokens = new TreeSet<>();
        for (Path root : TOKEN_SOURCES) {
            assertThat(root).as("source root").isDirectory();
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.filter(path -> path.toString().matches(".*\\.(java|html|js)")).toList()) {
                    String source = SOURCE_COMMENT.matcher(read(file)).replaceAll("");
                    Matcher body = ENUM_BODY.matcher(source);
                    while (body.find()) {
                        ENUM_CONSTANT.matcher(body.group(1)).results().forEach(found -> tokens.add(found.group(1)));
                    }
                    QUOTED_TOKEN.matcher(source).results().forEach(found -> tokens.add(found.group(1)));
                }
            }
        }
        return tokens;
    }

    private static void verifyThemeContrast(String theme, Map<String, String> tokens, List<String> failures) {
        Rgb surface = parseRgb(tokens.get("--bg-surface"), new Rgb(255, 255, 255));

        Map<String, Rgb> resolved = new HashMap<>();
        for (Map.Entry<String, String> entry : tokens.entrySet()) {
            String value = entry.getValue().strip();
            if (value.startsWith("#") || value.startsWith("rgb")) {
                resolved.put(entry.getKey(), parseRgb(value, surface));
            }
        }

        List<String[]> textPairs = List.of(
                new String[]{"--text-primary", "--bg-canvas"},
                new String[]{"--text-primary", "--bg-surface"},
                new String[]{"--text-primary", "--bg-surface-subtle"},
                new String[]{"--text-secondary", "--bg-canvas"},
                new String[]{"--text-secondary", "--bg-surface"},
                new String[]{"--text-secondary", "--bg-surface-subtle"},
                new String[]{"--text-muted", "--bg-canvas"},
                new String[]{"--text-muted", "--bg-surface"},
                new String[]{"--text-muted", "--bg-surface-subtle"},
                new String[]{"--accent", "--bg-canvas"},
                new String[]{"--accent", "--bg-surface"},
                new String[]{"--accent", "--bg-surface-subtle"},
                new String[]{"--accent", "--accent-soft"},
                new String[]{"--accent-hover", "--bg-canvas"},
                new String[]{"--accent-hover", "--bg-surface"},
                new String[]{"--accent-text", "--accent"},
                new String[]{"--accent-text", "--accent-hover"},
                new String[]{"--danger-solid-text", "--danger-solid"},
                new String[]{"--danger-solid-text", "--danger-solid-hover"},
                new String[]{"--success-text", "--success-bg"},
                new String[]{"--warning-text", "--warning-bg"},
                new String[]{"--danger-text", "--danger-bg"},
                new String[]{"--info-text", "--info-bg"},
                new String[]{"--neutral-text", "--neutral-bg"},
                new String[]{"--sidebar-text", "--bg-sidebar"},
                new String[]{"--sidebar-muted", "--bg-sidebar"},
                new String[]{"--sidebar-text", "--sidebar-active"},
                new String[]{"--workspace-text", "--workspace-surface"},
                new String[]{"--workspace-muted", "--workspace-surface"},
                new String[]{"--workspace-muted", "--workspace-end"},
                new String[]{"--text-on-accent-soft", "--accent-soft"},
                new String[]{"--text-inverse", "--success-border"});

        checkContrast(theme, "text", 4.5, textPairs, resolved, failures);

        List<String[]> uiPairs = List.of(
                new String[]{"--border-control", "--bg-surface"},
                new String[]{"--border-control", "--bg-canvas"},
                new String[]{"--focus-ring", "--bg-surface"},
                new String[]{"--focus-ring", "--bg-canvas"},
                new String[]{"--success-border", "--bg-surface"},
                new String[]{"--warning-border", "--bg-surface"},
                new String[]{"--danger-border", "--bg-surface"},
                new String[]{"--info-border", "--bg-surface"},
                new String[]{"--neutral-border", "--bg-surface"},
                new String[]{"--toggle-thumb", "--toggle-track-off"},
                new String[]{"--toggle-thumb-on", "--accent"},
                new String[]{"--toggle-track-off", "--bg-surface"});

        checkContrast(theme, "UI", 3.0, uiPairs, resolved, failures);
    }

    /** Adds a failure for each pair (foreground token, background token) whose contrast is below {@code minimum}. */
    private static void checkContrast(String theme, String kind, double minimum, List<String[]> pairs,
            Map<String, Rgb> resolved, List<String> failures) {
        for (String[] pair : pairs) {
            Rgb fg = resolved.get(pair[0]);
            Rgb bg = resolved.get(pair[1]);
            assertThat(fg).as(theme + " missing token " + pair[0]).isNotNull();
            assertThat(bg).as(theme + " missing token " + pair[1]).isNotNull();
            double ratio = contrastRatio(fg, bg);
            if (ratio < minimum) {
                failures.add(String.format(Locale.ROOT, "%s %s contrast %s on %s = %.2f (< %.1f)",
                        theme, kind, pair[0], pair[1], ratio, minimum));
            }
        }
    }

    private static Map<String, String> parseBlockTokens(String css, String header) {
        int start = css.indexOf(header);
        assertThat(start).as("block " + header).isGreaterThanOrEqualTo(0);
        int open = css.indexOf('{', start);
        int depth = 0;
        int end = -1;
        for (int i = open; i < css.length(); i++) {
            char c = css.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    end = i;
                    break;
                }
            }
        }
        assertThat(end).as("closing brace of " + header).isGreaterThan(open);
        String body = css.substring(open + 1, end);
        Map<String, String> map = new LinkedHashMap<>();
        int pos = 0;
        while (pos < body.length()) {
            int semi = body.indexOf(';', pos);
            if (semi < 0) {
                break;
            }
            String declaration = body.substring(pos, semi);
            pos = semi + 1;
            int colon = declaration.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String name = declaration.substring(0, colon).strip();
            String value = declaration.substring(colon + 1).strip();
            if (isCustomPropertyName(name) && !value.isEmpty()) {
                map.put(name, value);
            }
        }
        return map;
    }

    private static List<String> extractMediaPreludes(String css) {
        List<String> preludes = new ArrayList<>();
        int pos = 0;
        while (pos < css.length()) {
            int at = css.indexOf("@media", pos);
            if (at < 0) {
                break;
            }
            int afterAt = at + "@media".length();
            if (afterAt >= css.length() || !Character.isWhitespace(css.charAt(afterAt))) {
                pos = afterAt;
                continue;
            }
            int openBrace = css.indexOf('{', afterAt);
            if (openBrace < 0) {
                break;
            }
            String prelude = css.substring(afterAt, openBrace).strip();
            if (!prelude.isEmpty()) {
                preludes.add(prelude);
            }
            pos = openBrace + 1;
        }
        return preludes;
    }

    private static boolean isCustomPropertyName(String name) {
        if (name.length() < 3 || !name.startsWith("--")) {
            return false;
        }
        for (int i = 2; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean allowed = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-';
            if (!allowed) {
                return false;
            }
        }
        return true;
    }

    private static Rgb parseRgb(String raw, Rgb backdrop) {
        String value = raw.strip();
        if (value.startsWith("#")) {
            String hex = value.substring(1);
            if (hex.length() == 3) {
                int r = Integer.parseInt(String.valueOf(hex.charAt(0)).repeat(2), 16);
                int g = Integer.parseInt(String.valueOf(hex.charAt(1)).repeat(2), 16);
                int b = Integer.parseInt(String.valueOf(hex.charAt(2)).repeat(2), 16);
                return new Rgb(r, g, b);
            }
            if (hex.length() == 6) {
                return new Rgb(
                        Integer.parseInt(hex.substring(0, 2), 16),
                        Integer.parseInt(hex.substring(2, 4), 16),
                        Integer.parseInt(hex.substring(4, 6), 16));
            }
            throw new IllegalArgumentException("unsupported hex color: " + value);
        }
        Matcher m = RGBA.matcher(value);
        if (m.matches()) {
            int r = Integer.parseInt(m.group(1));
            int g = Integer.parseInt(m.group(2));
            int b = Integer.parseInt(m.group(3));
            double alpha = m.group(4) == null ? 1.0 : Double.parseDouble(m.group(4));
            return new Rgb(
                    r * alpha + backdrop.r() * (1.0 - alpha),
                    g * alpha + backdrop.g() * (1.0 - alpha),
                    b * alpha + backdrop.b() * (1.0 - alpha));
        }
        throw new IllegalArgumentException("unsupported color value: " + value);
    }

    private static double contrastRatio(Rgb a, Rgb b) {
        double l1 = relativeLuminance(a);
        double l2 = relativeLuminance(b);
        return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
    }

    private static double relativeLuminance(Rgb color) {
        return 0.2126 * linear(color.r()) + 0.7152 * linear(color.g()) + 0.0722 * linear(color.b());
    }

    private static double linear(double channel255) {
        double c = channel255 / 255.0;
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static void addTokens(Set<String> out, String value) {
        for (String token : value.trim().split("\\s+")) {
            if (!token.isEmpty() && !token.endsWith("-") && token.matches("[a-zA-Z_][a-zA-Z0-9_-]*")) {
                out.add(token);
            }
        }
    }

    private static String stripComments(String css) {
        return CSS_COMMENT.matcher(css).replaceAll("");
    }

    private static String read(Path path) throws IOException {
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    /** The scripts of the application (the module tree and theme-init.js), without the vendored libraries. */
    private static List<Path> appScripts() throws IOException {
        Path vendor = JS_DIR.resolve("vendor");
        try (Stream<Path> files = Files.walk(JS_DIR)) {
            return files.filter(path -> path.toString().endsWith(".js") && !path.startsWith(vendor)).sorted().toList();
        }
    }

    private record Rgb(double r, double g, double b) {
    }
}
