// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.console.McpStatus;
import org.veridger.admin.console.SafeMarkdown;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.CheckOutcome;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.MilestoneReadinessState;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.VerificationVerdict;

/**
 * Static architecture checks for the six-layer admin stylesheet, design tokens, light/dark WCAG 2.2 AA contrast ratios,
 * responsive breakpoint allow-list, single JS breakpoint boundary, and template-to-CSS class coverage.
 */
@VeridgerKind("UNIT")
class AdminCssArchitectureTest {

    private static final Path RESOURCES = Path.of("src", "main", "resources");
    private static final Path CSS_DIR = RESOURCES.resolve(Path.of("static", "css"));
    private static final Path JS_DIR = RESOURCES.resolve(Path.of("static", "js"));
    private static final Path TEMPLATES_DIR = RESOURCES.resolve("templates");

    /**
     * The values {@code data-state} takes from a record or a server: the states that the pages show in a badge and the states of the MCP server.
     */
    private static final Set<String> STATES = Stream.concat(
            Stream.of(IssueStatus.values(), SpecStatus.values(), TaskState.values(),
                            CodeState.values(), AdrStatus.values(), MilestoneStatus.values(),
                            MilestoneReadinessState.values(), TestCasePriority.values(), VerificationVerdict.values(),
                            CheckOutcome.values(), McpStatus.State.values())
                    .flatMap(Stream::of).map(Enum::name),
            Stream.of(CheckResult.values()).map(CheckResult::token)).collect(Collectors.toUnmodifiableSet());

    /** The colors CSS knows by name; {@code transparent}, {@code currentColor} and the system colors are no colors of a theme. */
    private static final Set<String> NAMED_COLORS = Set.of(("aliceblue antiquewhite aqua aquamarine azure beige bisque black "
            + "blanchedalmond blue blueviolet brown burlywood cadetblue chartreuse chocolate coral cornflowerblue cornsilk "
            + "crimson cyan darkblue darkcyan darkgoldenrod darkgray darkgreen darkgrey darkkhaki darkmagenta darkolivegreen "
            + "darkorange darkorchid darkred darksalmon darkseagreen darkslateblue darkslategray darkslategrey darkturquoise "
            + "darkviolet deeppink deepskyblue dimgray dimgrey dodgerblue firebrick floralwhite forestgreen fuchsia gainsboro "
            + "ghostwhite gold goldenrod gray green greenyellow grey honeydew hotpink indianred indigo ivory khaki lavender "
            + "lavenderblush lawngreen lemonchiffon lightblue lightcoral lightcyan lightgoldenrodyellow lightgray lightgreen "
            + "lightgrey lightpink lightsalmon lightseagreen lightskyblue lightslategray lightslategrey lightsteelblue "
            + "lightyellow lime limegreen linen magenta maroon mediumaquamarine mediumblue mediumorchid mediumpurple "
            + "mediumseagreen mediumslateblue mediumspringgreen mediumturquoise mediumvioletred midnightblue mintcream "
            + "mistyrose moccasin navajowhite navy oldlace olive olivedrab orange orangered orchid palegoldenrod palegreen "
            + "paleturquoise palevioletred papayawhip peachpuff peru pink plum powderblue purple rebeccapurple red rosybrown "
            + "royalblue saddlebrown salmon sandybrown seagreen seashell sienna silver skyblue slateblue slategray slategrey "
            + "snow springgreen steelblue tan teal thistle tomato turquoise violet wheat white whitesmoke yellow yellowgreen")
            .split(" "));
    private static final Pattern COLOR_LITERAL = Pattern.compile(
            "#[0-9a-fA-F]{3,8}\\b|(?<![\\w-])(?:rgba?|hsla?|hwb|lab|lch|oklab|oklch|color|color-mix|device-cmyk)\\(",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern RULE = Pattern.compile("([^{};]+)\\{([^{}]*)}");
    /** The system colors that the style sheets use, which are there for forced colors only. */
    private static final String SYSTEM_COLOR = "(?:ButtonText|Canvas|CanvasText|Highlight|HighlightText)\\s*(?:;|$)";
    /**
     * A color or a background with its value; that of a system color is none, and a picture counts when it is a gradient. The
     * names of CSS are the same in capitals.
     */
    private static final Pattern PAINT = Pattern.compile("(?:^|;)\\s*(color(?=\\s*:)|background)(?:-color|-image(?=[^;]*gradient))?\\s*:"
            + "\\s*+(?!" + SYSTEM_COLOR + ")([^;]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern TOKEN = Pattern.compile("var\\(\\s*(--[a-z0-9-]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern IS = Pattern.compile(":is\\(((?:[^()]|\\([^()]*\\))*)\\)");
    private static final Pattern WHERE = Pattern.compile(":where\\(((?:[^()]|\\([^()]*\\))*)\\)");
    /** A negation, which counts as much as what it excludes: group 1 is the first of that. */
    private static final Pattern NOT = Pattern.compile(":not\\(([^(),]+)[^()]*\\)");
    /** What an element has inside, which counts as much as that: group 1 is the first of it. */
    private static final Pattern HAS = Pattern.compile(":has\\(([^(),]+)[^()]*\\)");
    private static final Pattern SIMPLE_SELECTOR = Pattern.compile(
            "::?[\\w-]+(?:\\((?:[^()]|\\([^()]*\\))*\\))?|\\[[^]]*]|[.#][\\w-]+|[\\w-]+");
    private static final Pattern OPACITY = Pattern.compile("(?:^|;)\\s*opacity\\s*:\\s*([0-9.]+)(%?)");
    /** An element that cannot be used now may be faded: WCAG asks no contrast of it. */
    private static final Pattern FADED_SELECTOR = Pattern.compile(":disabled|\\[aria-busy|\\[aria-disabled|\\.disabled\\b");

    private static final List<String> LAYER_FILES = List.of(
            "tokens.css", "base.css", "layout.css", "components.css", "pages.css", "utilities.css");
    private static final Set<String> ALLOWED_WIDTH_MEDIA = Set.of(
            "(min-width: 37.5rem)", "(min-width: 52.5rem)", "(min-width: 75rem)", "(min-width: 100rem)");
    private static final Set<Integer> ALLOWED_FONT_WEIGHTS = Set.of(400, 500, 600, 700);

    private static final Pattern CSS_COMMENT = Pattern.compile("/\\*(?s:.*?)\\*/");
    private static final Pattern WIDTH_CLAUSE = Pattern.compile("\\((?:min|max)?-?width\\s*:[^)]+\\)");
    private static final Pattern MATCH_MEDIA = Pattern.compile("matchMedia\\s*\\(\\s*[\"']([^\"']+)[\"']\\s*\\)");
    private static final Pattern UNREADABLE_BREAKPOINT = Pattern.compile("matchMedia\\s*\\((?!\\s*[\"'])|\\b(?:inner|outer)Width\\b");
    private static final Pattern RGBA = Pattern.compile(
            "rgba?\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)(?:\\s*,\\s*([0-9.]+))?\\s*\\)");
    private static final Pattern FONT_SIZE = Pattern.compile("(?:^|;)\\s*font-size\\s*:([^;]+)");
    /** A length in a size of a text, also one that is a part of {@code clamp()}: group 1 is the number, group 2 the unit. */
    private static final Pattern FONT_LENGTH = Pattern.compile("(?<![\\w.-])([0-9.]+)(px|pt|rem|em)\\b");
    /** The smallest text, 12px, in each unit; {@code em} is taken on the text of the page. */
    private static final Map<String, Double> SMALLEST_TEXT = Map.of("px", 12.0, "pt", 9.0, "rem", 0.75, "em", 0.75);
    private static final Pattern WHOLE_VIEWPORT_WIDTH = Pattern.compile("\\b100[dsl]?vw\\b");
    private static final Pattern MIN_WIDTH = Pattern.compile("(?:^|;)\\s*min-width\\s*:\\s*+(?!0)");
    /** What no browser needs any more: the scrolling prefix of an old iOS and the old spelling of overflow-wrap: anywhere. */
    private static final Pattern OUTDATED = Pattern.compile("-webkit-overflow-scrolling\\b|\\bword-break\\s*:\\s*break-word\\b");
    private static final Pattern FONT_WEIGHT_NUM = Pattern.compile("font-weight\\s*:\\s*(\\d{3})\\b");
    private static final Pattern CSS_CLASS_DECL = Pattern.compile("\\.([a-zA-Z_][a-zA-Z0-9_-]*)");
    private static final Pattern HTML_CLASS_ATTR = Pattern.compile("(?<![:\\-])\\bclass=\"([^\"]+)\"");
    private static final Pattern TH_CLASS_EXPR = Pattern.compile("th:class(?:append)?=\"([^\"]+)\"");
    private static final Pattern TH_COMPARISON = Pattern.compile("[!=]=\\s*'[^']*'");
    private static final Pattern SINGLE_QUOTED = Pattern.compile("'([^']*)'");
    private static final Pattern JS_CLASS_NAME = Pattern.compile("\\bclassName\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern JS_CLASS_LIST = Pattern.compile(
            "classList\\.(?:add|remove|toggle|contains)\\(([^)]+)\\)");
    private static final Pattern JS_SELECTOR = Pattern.compile(
            "(?:querySelector(?:All)?|closest|matches)\\(\\s*\"([^\"]+)\"\\s*\\)");
    private static final Pattern JS_STRING = Pattern.compile("\"([^\"]+)\"");
    private static final Pattern TABULATOR_CLASS_TOKEN = Pattern.compile(
            "(?<![a-zA-Z0-9_-])(tabulator(?:-[a-zA-Z0-9_-]+)?)(?![a-zA-Z0-9_-])");

    /** A selector of a data attribute: group 1 is its name, group 2 the rest of the brackets (an operator and a value). */
    private static final Pattern CSS_DATA_SELECTOR = Pattern.compile("\\[\\s*(data-[a-zA-Z0-9-]+)([^]]*)]");
    private static final Pattern CSS_FIXED_VALUE = Pattern.compile("\\s*=\\s*\"([^\"]*)\"\\s*");
    /** A style for a current item: group 1 is the class around the item, group 2 its own, group 3 the value it names. */
    private static final Pattern CURRENT_STYLE = Pattern.compile("(\\.[\\w-]+ )?(\\.[\\w-]+)\\[aria-current(?:=\"([a-z]+)\")?]");
    /** A comment of a template, but not one whose content Thymeleaf reads as a part of the template. */
    private static final Pattern HTML_COMMENT = Pattern.compile("<!--(?!/\\*/).*?-->", Pattern.DOTALL);
    private static final Pattern HTML_TAG = Pattern.compile("<[a-zA-Z][\\w:-]*((?:\"[^\"]*\"|'[^']*'|[^>\"'])*)>");
    private static final Pattern HTML_ATTRIBUTE = Pattern.compile("([\\w:-]+)(?:\\s*=\\s*\"([^\"]*)\")?");
    /** One assignment of a {@code th:attr}: a data attribute and its expression, up to the next assignment. */
    private static final Pattern TH_ATTR_DATA = Pattern.compile(
            "(?<![\\w-])(data-[a-z0-9-]+)=(.*?)(?=,\\s*[a-z][\\w:-]*=|$)", Pattern.DOTALL);
    private static final Pattern JS_LINE_COMMENT = Pattern.compile("(?m)^\\s*//.*$");
    private static final Pattern JS_DATASET_WRITE = Pattern.compile("\\.dataset\\.(\\w+)\\s*=(?!=)([^;]*)");
    private static final Pattern JS_ATTRIBUTE_WRITE = Pattern.compile(
            "\\.(?:set|toggle)Attribute\\(\\s*\"(data-[a-z0-9-]+)\"([^;]*)");
    private static final Pattern JS_COMPARISON = Pattern.compile("[!=]==?\\s*\"[^\"]*\"");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5980")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5981")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5982")
    @Test
    @DisplayName("sidebar organizes existing routes into five groups without /codes (direct /codes URL stays active) and bottom nav exposes five compact tabs")
    void navigationGroupsAndBottomTabsPreserveRoutes() throws IOException {
        String fragments = read(TEMPLATES_DIR.resolve("fragments.html"));
        for (String groupKey : List.of("nav.group.work", "nav.group.quality", "nav.group.records",
                "nav.group.management", "nav.group.system")) {
            assertThat(fragments).as("sidebar group " + groupKey).contains("#{" + groupKey + "}");
        }
        for (String route : List.of("@{/}", "@{/issues}", "@{/specs}", "@{/tasks}", "@{/milestones}",
                "@{/verifications}", "@{/deliverables}", "@{/adrs}", "@{/history}",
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5983")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5984")
    @Test
    @DisplayName("JavaScript has exactly one width matchMedia boundary: (min-width: 75rem) in admin/shell.js, no media query that is "
            + "put together or kept elsewhere, and no width of the window")
    void jsUsesSingleWidthMatchMediaBoundary() throws IOException {
        List<String> widthQueries = new ArrayList<>();
        List<String> unreadable = new ArrayList<>();
        for (Path file : appScripts()) {
            String name = JS_DIR.relativize(file).toString().replace('\\', '/');
            String js = read(file);
            mediaQueries(js).stream().filter(query -> query.contains("width")).forEach(query -> widthQueries.add(name + ":" + query));
            unreadableBreakpoints(js).forEach(found -> unreadable.add(name + ": " + found));
        }
        assertThat(widthQueries).containsExactly("admin/shell.js:(min-width: 75rem)");
        assertThat(unreadable).as("JS files must share the matchMedia of admin/shell.js").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8016")
    @Test
    @DisplayName("the check of breakpoints in scripts reads a media query in either quotes and refuses a template, a variable and the "
            + "width of the window")
    void theBreakpointCheckKnowsWhatItCannotRead() {
        assertThat(mediaQueries("matchMedia('(min-width: 1px)'); window.matchMedia( \"print\" )"))
                .containsExactly("(min-width: 1px)", "print");
        assertThat(unreadableBreakpoints("window.matchMedia && matchMedia('print')")).isEmpty();
        for (String script : List.of("matchMedia(`(min-width: ${x}px)`)", "matchMedia(QUERY)", "if (600 < innerWidth) {}",
                "const { innerWidth: w } = window;", "window.outerWidth > 9")) {
            assertThat(unreadableBreakpoints(script)).as(script).hasSize(1);
        }
    }

    /** The media queries that {@code js} asks for as plain text. */
    private static List<String> mediaQueries(String js) {
        return MATCH_MEDIA.matcher(js).results().map(found -> found.group(1).strip()).toList();
    }

    /** What {@code js} asks of the window that is no media query in plain text. */
    private static List<String> unreadableBreakpoints(String js) {
        return UNREADABLE_BREAKPOINT.matcher(js).results().map(MatchResult::group).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5985")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5986")
    @Test
    @DisplayName("all light and dark design token pairs satisfy WCAG 2.2 AA contrast (>= 4.5:1 text, >= 3.0:1 UI)")
    void lightAndDarkTokenContrastMeetsWcagAa() throws IOException {
        List<String> failures = new ArrayList<>();
        tokensOfThemes().forEach((theme, tokens) -> verifyThemeContrast(theme, tokens, failures));
        assertThat(failures).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7031")
    @Test
    @DisplayName("the text color and the background that the rules give an element, in one rule, in several or by the element "
            + "around it, are a pair of at least 4.5:1, light and dark")
    void everyRuleSetsAReadablePair() throws IOException {
        List<String> sheets = new ArrayList<>();
        for (String name : LAYER_FILES) {
            sheets.add(stripComments(read(CSS_DIR.resolve(name))));
        }
        Map<String, Map<String, String>> themes = tokensOfThemes();
        Map<String, List<String[]>> pairs = textPairs(sheets, themes.get("light"));
        List<String> failures = new ArrayList<>();
        pairs.forEach((selector, ofSelector) -> themes.forEach((theme, tokens) ->
                checkContrast(theme + " " + selector, "text", 4.5, ofSelector, tokens, failures)));
        assertThat(pairs).as("selectors with a text color and a background").hasSizeGreaterThan(150);
        assertThat(failures).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7973")
    @Test
    @DisplayName("the check of text colors follows the cascade: important values, fallbacks, gradients, choices of selectors, the "
            + "background of an element around the text and the rule that wins over another")
    void theTextColorCheckFollowsTheCascade() {
        Map<String, String> tokens = Map.of("--ink", "#000000", "--faint", "#999999", "--paper", "#ffffff", "--shade", "#eeeeee");
        Map<String, String> shown = new LinkedHashMap<>();
        textPairs(List.of("", """
                .important { color: var(--ink); background: var(--shade) !important; }
                .fallback { color: var(--faint, var(--ink)); background: var(--unknown, var(--paper)); }
                .gradient { color: var(--ink); background: linear-gradient(120deg, var(--paper) 35%, var(--shade)); }
                .parent { background: var(--paper); }
                .parent > .line .child { color: var(--faint); }
                .other { background: var(--shade); }
                .other + .child { color: var(--ink); }
                .state { color: var(--faint); background: var(--shade); }
                .clear { background: var(--shade); }
                .parent .clear { color: var(--ink); background: transparent; }
                :is(.one, .two):not(:disabled, .off) { color: var(--ink); background: var(--paper); }
                .plain { color: var(--faint); }
                """, """
                :where(.late, .state) { background: var(--paper); }
                .late { color: var(--ink); }
                .forced { color: var(--ink); background: Highlight; }
                .capitals { COLOR: VAR(--ink); Background-Image: Linear-Gradient(red, VAR(--shade)); }
                .important { background: var(--paper); }
                """), tokens).forEach((selector, pairs) -> shown.put(selector, pairs.stream().map(pair -> String.join(" on ", pair))
                        .collect(Collectors.joining(", "))));

        assertThat(shown).containsExactlyInAnyOrderEntriesOf(Map.of(
                ".important", "--ink on --shade",
                ".fallback", "--faint on --paper, --ink on --paper",
                ".gradient", "--ink on --paper, --ink on --shade",
                ".parent > .line .child", "--faint on --paper",
                ".state", "--faint on --paper",
                ".parent .clear", "--ink on --paper",
                ".one:not(:disabled, .off)", "--ink on --paper",
                ".two:not(:disabled, .off)", "--ink on --paper",
                ".late", "--ink on --paper",
                ".capitals", "--ink on --shade"));
    }

    /**
     * The pairs of a text color and a background, both design tokens, that the elements of each selector of {@code sheets} show;
     * the sheets are in the order of their layers. A drawn part ({@code ::before}) has no text, and one that cannot be used now
     * needs no contrast.
     */
    private static Map<String, List<String[]>> textPairs(List<String> sheets, Map<String, String> tokens) {
        List<Paint> paints = paints(sheets);
        Map<String, List<String[]>> pairs = new LinkedHashMap<>();
        for (Paint paint : paints) {
            if (paint.selector().contains("::") || FADED_SELECTOR.matcher(NOT.matcher(paint.selector()).replaceAll("")).find()) {
                continue;
            }
            List<String> colors = shown("color", paint.path(), paints);
            List<String[]> ofSelector = shown("background", paint.path(), paints).stream()
                    .flatMap(background -> colors.stream().map(color -> new String[]{color, background}))
                    .filter(pair -> Stream.of(pair).allMatch(token -> isColor(tokens.getOrDefault(token, "")))).toList();
            if (!ofSelector.isEmpty()) {
                pairs.put(paint.selector(), ofSelector);
            }
        }
        return pairs;
    }

    /** The colors and the backgrounds that the rules of {@code sheets} give. */
    private static List<Paint> paints(List<String> sheets) {
        List<Paint> paints = new ArrayList<>();
        for (int layer = 0; layer < sheets.size(); layer++) {
            for (Rule rule : rules(sheets.get(layer))) {
                for (MatchResult found : PAINT.matcher(rule.body()).results().toList()) {
                    // an important value wins over the others, and among important ones the earlier layer does
                    int place = found.group(2).contains("!important") ? 2 * sheets.size() - layer : layer;
                    List<String> tokens = TOKEN.matcher(found.group(2)).results().map(token -> token.group(1)).toList();
                    for (String selector : choices(rule.selector(), IS)) {
                        long rank = (place * 1_000_000L + weight(selector)) * 1_000_000L + paints.size();
                        choices(selector, WHERE).forEach(one ->
                                paints.add(new Paint(found.group(1).toLowerCase(Locale.ROOT), one, path(one), rank, tokens)));
                    }
                }
            }
        }
        return paints;
    }

    /** The selectors of a list, with one for each choice that {@code function} ({@code :is()} or {@code :where()}) offers. */
    private static List<String> choices(String selectors, Pattern function) {
        List<String> all = new ArrayList<>();
        for (String selector : parts(selectors, ',')) {
            Matcher choice = function.matcher(selector);
            if (choice.find()) {
                choices(choice.group(1), function).forEach(one -> all.addAll(choices(
                        selector.substring(0, choice.start()) + one + selector.substring(choice.end()), function)));
            } else {
                all.add(selector);
            }
        }
        return all;
    }

    /** The parts of a selector between the separators that are not in brackets. */
    private static List<String> parts(String selector, char separator) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int at = 0; at < selector.length(); at++) {
            char c = selector.charAt(at);
            if (c == '(' || c == '[') {
                depth++;
            } else if (c == ')' || c == ']') {
                depth--;
            } else if (c == separator && depth == 0) {
                parts.add(selector.substring(start, at).strip());
                start = at + 1;
            }
        }
        parts.add(selector.substring(start).strip());
        return parts;
    }

    /** The weight of a selector: 10000 for each id, 100 for each class, attribute and pseudo-class, 1 for each element. */
    private static long weight(String selector) {
        String counted = HAS.matcher(NOT.matcher(WHERE.matcher(selector).replaceAll("")).replaceAll("$1")).replaceAll("$1");
        return SIMPLE_SELECTOR.matcher(counted).results().map(MatchResult::group).mapToLong(simple -> {
            if (simple.startsWith("#")) {
                return 10_000;
            }
            return simple.startsWith("::") || Character.isLetter(simple.charAt(0)) ? 1 : 100;
        }).sum();
    }

    /** What a selector asks of each element from the outside in; what it asks of a sibling before an element belongs to that. */
    private static List<Set<String>> path(String selector) {
        List<Set<String>> path = new ArrayList<>();
        Set<String> asked = new TreeSet<>();
        for (String step : parts(selector.replaceAll("\\s*([+~])\\s*", "$1 ").replaceAll("\\s*>\\s*", " "), ' ')) {
            if (step.endsWith("+") || step.endsWith("~")) {
                asked.add(step);
            } else {
                SIMPLE_SELECTOR.matcher(step).results().map(MatchResult::group).forEach(asked::add);
                path.add(asked);
                asked = new TreeSet<>();
            }
        }
        return path;
    }

    /** The tokens of the color or the background that an element shows: its own or, without one, that of what is around it. */
    private static List<String> shown(String property, List<Set<String>> path, List<Paint> paints) {
        for (int depth = path.size(); depth > 0; depth--) {
            List<Set<String>> element = path.subList(0, depth);
            List<String> tokens = paints.stream()
                    .filter(paint -> paint.property().equals(property) && paint.appliesTo(element))
                    .max(Comparator.comparingLong(Paint::rank)).map(Paint::tokens).orElse(List.of());
            if (!tokens.isEmpty()) {
                return tokens;
            }
        }
        return List.of();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7032")
    @Test
    @DisplayName("only an element that cannot be used now is faded: an opacity would take the contrast of any other text away")
    void onlyUnusableElementsAreFaded() throws IOException {
        List<String> faded = new ArrayList<>();
        for (String name : LAYER_FILES) {
            faded(stripComments(read(CSS_DIR.resolve(name)))).forEach(selector -> faded.add(name + ": " + selector));
        }
        assertThat(faded).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8017")
    @Test
    @DisplayName("the check for faded elements tells an element that cannot be used from one that is not such an element")
    void theFadeCheckKnowsANegation() {
        assertThat(faded("""
                button:disabled, a:is(.x, [aria-disabled="true"]) { opacity: 0.5; }
                .toggle-input { opacity: 0; }
                .shown { opacity: 1; }
                """)).isEmpty();
        assertThat(faded("""
                button:not(:disabled) { opacity: 0.2; }
                button:not(.a, :disabled) { opacity: 20%; }
                button:disabled, .hint { opacity: .5 }
                """)).containsExactly("button:not(:disabled)", "button:not(.a, :disabled)", "button:disabled, .hint");
    }

    /** The selectors of the rules of {@code css} that fade an element that can be used. */
    private static List<String> faded(String css) {
        List<String> faded = new ArrayList<>();
        for (Rule rule : rules(css)) {
            boolean unusable = parts(rule.selector(), ',').stream().allMatch(
                    selector -> FADED_SELECTOR.matcher(NOT.matcher(selector).replaceAll("")).find());
            OPACITY.matcher(rule.body()).results().forEach(found -> {
                double value = Double.parseDouble(found.group(1)) / (found.group(2).isEmpty() ? 1 : 100);
                // the input of a switch is there for the keyboard and drawn by its track
                boolean hiddenInput = value == 0 && ".toggle-input".equals(rule.selector());
                if (value < 1 && !hiddenInput && !unusable) {
                    faded.add(rule.selector());
                }
            });
        }
        return faded;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7033")
    @Test
    @DisplayName("on the dark page, where a dark shadow shows nothing, a column that stays in place has a light line at its edge")
    void darkStickyColumnsHaveALightEdge() throws IOException {
        Map<String, String> dark = parseBlockTokens(stripComments(read(CSS_DIR.resolve("tokens.css"))),
                ":root[data-theme=\"dark\"] {");
        for (String token : List.of("--shadow-sticky-col-l", "--shadow-sticky-col-r")) {
            assertThat(dark.get(token)).as(token).matches(".*inset -?1px 0 0 rgba\\(1\\d\\d, 1\\d\\d, 1\\d\\d, 0\\.\\d+\\).*");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5987")
    @Test
    @DisplayName("CSS obeys typography, viewport-unit, and non-matrix table min-width invariants")
    void cssTypographyViewportAndTableInvariants() throws IOException {
        String base = stripComments(read(CSS_DIR.resolve("base.css")));
        assertThat(base).containsPattern("html\\s*\\{[^}]*font-size\\s*:\\s*100%");

        List<String> failures = new ArrayList<>();
        for (String name : LAYER_FILES) {
            String css = stripComments(read(CSS_DIR.resolve(name)));
            unfit(css).forEach(found -> failures.add(name + ": " + found));
            Matcher weight = FONT_WEIGHT_NUM.matcher(css);
            while (weight.find()) {
                int value = Integer.parseInt(weight.group(1));
                if (!ALLOWED_FONT_WEIGHTS.contains(value)) {
                    failures.add(name + ": disallowed font-weight " + value);
                }
            }
        }

        assertThat(failures).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8018")
    @Test
    @DisplayName("the check of text sizes and widths finds a small text in every unit and in clamp(), the whole width of the window in "
            + "every kind, an outdated property and a table with a width it does not go below")
    void theSizeCheckKnowsEveryNotation() {
        for (String rule : List.of(".a { font-size: 11px }", ".a { font-size: clamp(8px, 1vw, 20px); }", ".a { font-size: 8pt; }",
                ".a { color: red; font-size: 0.5em; }", ".a { width: 100vw; }", ".a { width: 100dvw; }",
                ".a { width: calc(100svw - 1px); }",
                ".a { overflow: auto; -webkit-overflow-scrolling: touch; }", ".a { word-break: break-word; }",
                ".table-wrap > table.session-table { min-width: 900px; }", ".a, .b .history-table { min-width: 40rem; }")) {
            assertThat(unfit(rule)).as(rule).hasSize(1);
        }
        assertThat(unfit("""
                .a { font-size: clamp(var(--text-2xl), 1.5rem + 1.1vw, var(--text-4xl)); min-width: 40rem; }
                .a { overflow-wrap: break-word; word-break: break-all; }
                .grant-matrix, .adaptive-table { min-width: 0; font-size: 0.875em; }
                .table-wrap--matrix > table { min-width: 900px; }
                .milestone-table .cell-left { min-width: 13rem; }
                """)).isEmpty();
    }

    /** What the rules of {@code css} set that does not fit a small screen or cannot be read. */
    private static List<String> unfit(String css) {
        List<String> unfit = new ArrayList<>();
        for (Rule rule : rules(css)) {
            FONT_SIZE.matcher(rule.body()).results().flatMap(size -> FONT_LENGTH.matcher(size.group(1)).results())
                    .filter(length -> Double.parseDouble(length.group(1)) < SMALLEST_TEXT.get(length.group(2)))
                    .forEach(length -> unfit.add(rule.selector() + ": text of " + length.group()));
            if (WHOLE_VIEWPORT_WIDTH.matcher(rule.body()).find()) {
                unfit.add(rule.selector() + ": the width of the window, scroll bar included");
            }
            OUTDATED.matcher(rule.body()).results().forEach(old -> unfit.add(rule.selector() + ": outdated " + old.group()));
            // only the grant matrix scrolls sideways
            boolean ofATable = parts(rule.selector(), ',').stream().filter(selector -> !selector.contains("matrix"))
                    .map(selector -> parts(selector, ' ').getLast()).anyMatch(last -> last.matches("table\\b.*|.*-table\\b(?!-).*"));
            if (ofATable && MIN_WIDTH.matcher(rule.body()).find()) {
                unfit.add(rule.selector() + ": a table with a min-width");
            }
        }
        return unfit;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5988")
    @Test
    @DisplayName("every CSS class used by templates or scripts is defined, and no defined CSS class is unused")
    void templateAndScriptClassesMatchStylesheets() throws IOException {
        Set<String> defined = new TreeSet<>();
        for (String name : LAYER_FILES) {
            String css = stripComments(read(CSS_DIR.resolve(name)));
            String withoutValues = css.replaceAll(":[^;{}]+(?=[;}])", "");
            Matcher decl = CSS_CLASS_DECL.matcher(withoutValues);
            while (decl.find()) {
                defined.add(decl.group(1));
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

        // The classes that Java gives: the wrapper of a Markdown table (SafeMarkdown) and the badges of the test screens (TestPages).
        for (String source : List.of("SafeMarkdown.java", "TestPages.java")) {
            Set<String> given = Pattern.compile("\"((?:md|badge)-[a-zA-Z0-9_-]+)\"")
                    .matcher(read(Path.of("src", "main", "java", "org", "veridger", "admin", "console", source))).results()
                    .map(found -> found.group(1)).collect(Collectors.toSet());
            assertThat(given).as("classes given by " + source).isNotEmpty();
            used.addAll(given);
        }

        Set<String> undefined = new TreeSet<>(used);
        undefined.removeAll(defined);

        Set<String> unused = unusedClasses(defined, used, tabulatorClasses);

        assertThat(undefined).as("classes used in templates/JS without CSS definition").isEmpty();
        assertThat(unused).as("CSS classes unused by templates/JS").isEmpty();

    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7034")
    @Test
    @DisplayName("every data attribute that a style selects, and every fixed value it names, is given by a template, a script "
            + "or the application: any other style never applies")
    void everyDataAttributeOfAStyleIsGiven() throws IOException {
        Map<String, Set<String>> given = new HashMap<>();
        try (Stream<Path> templates = Files.list(TEMPLATES_DIR)) {
            for (Path file : templates.filter(path -> path.toString().endsWith(".html")).toList()) {
                addAttributesOfMarkup(given, read(file));
            }
        }
        for (Path file : appScripts()) {
            addAttributesOfScript(given, read(file));
        }
        addAttributesOfMarkup(given, new SafeMarkdown().render("| a | b | c |\n| :-- | :-: | --: |\n| 1 | 2 | 3 |"));
        assertThat(given).as("a badge takes its state from a record").containsKey("data-state");
        given.get("data-state").addAll(STATES);

        StringBuilder css = new StringBuilder();
        for (String name : LAYER_FILES) {
            css.append(stripComments(read(CSS_DIR.resolve(name))));
        }
        List<String> selectors = CSS_DATA_SELECTOR.matcher(css).results().map(MatchResult::group).toList();
        assertThat(selectors).as("selectors of data attributes")
                .contains("[data-state=\"VERIFIED\"]", "[data-scroll-lock]", "[data-align=\"left\"]", "[data-tone=\"alert\"]");
        assertThat(neverGiven(css.toString(), given)).as("data attributes of styles that nothing gives").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7035")
    @Test
    @DisplayName("the check of data attributes tells an attribute that is given from one that is only read or compared, and "
            + "refuses a badge of a state that no record has")
    void theDataAttributeCheckKnowsWhatGivesAnAttribute() {
        Map<String, Set<String>> given = new HashMap<>();
        addAttributesOfMarkup(given, """
                <!-- <p data-commented="a"></p> -->
                <p data-fixed="one" data-bare title="data-in-text"></p>
                <p th:data-tone="${x == 'compared'} ? 'warn' : 'info'" th:attr="data-first=${a},data-second=${b} ? 'yes' : 'no'"></p>
                """);
        addAttributesOfScript(given, """
                // el.dataset.commented = "a";
                el.dataset.openState = mode === "compared" ? "wide" : "narrow";
                if (el.dataset.onlyRead === "x") { root.toggleAttribute("data-locked", true); }
                root.setAttribute("data-theme", dark ? "dark" : "light");
                el.querySelector("[data-only-selected]");
                """);
        assertThat(given.keySet()).containsExactlyInAnyOrder("data-fixed", "data-bare", "data-tone", "data-first",
                "data-second", "data-open-state", "data-locked", "data-theme");
        assertThat(neverGiven("""
                [data-fixed="one"] [data-bare] [data-tone="warn"] [data-tone="info"] [data-first] [data-second="no"] {}
                [data-open-state="narrow"] [data-locked] [data-theme="dark"] {}
                """, given)).isEmpty();
        List<String> dead = List.of("[data-fixed=\"two\"]", "[data-tone=\"compared\"]", "[data-first=\"yes\"]",
                "[data-open-state=\"compared\"]", "[data-only-read]", "[data-only-selected]", "[data-commented]",
                "[data-in-text]", "[data-tone^=\"warn\"]", "[data-tone=warn]");
        assertThat(neverGiven(String.join(" ", dead) + " {}", given)).containsExactlyInAnyOrderElementsOf(dead);
        assertThat(neverGiven(".badge:is([data-state=\"FAILED\"], [data-state=\"CRITICAL\"], [data-state=\"DONE\"], "
                + "[data-state=\"OPEN\"], [data-state=\"passed\"], [data-state=\"UP\"]) {}", Map.of("data-state", STATES)))
                .containsExactlyInAnyOrder("[data-state=\"FAILED\"]", "[data-state=\"CRITICAL\"]", "[data-state=\"DONE\"]");
    }

    /**
     * The selectors of data attributes in {@code css} that never match: nothing gives the attribute, or not that value. A
     * selector with another operator than {@code =} or a value without quotes is not understood and counts as one, too.
     */
    private static Set<String> neverGiven(String css, Map<String, Set<String>> given) {
        Set<String> never = new TreeSet<>();
        Matcher selector = CSS_DATA_SELECTOR.matcher(css);
        while (selector.find()) {
            Set<String> values = given.get(selector.group(1));
            Matcher fixed = CSS_FIXED_VALUE.matcher(selector.group(2));
            boolean matches = values != null
                    && (selector.group(2).isBlank() || fixed.matches() && values.contains(fixed.group(1)));
            if (!matches) {
                never.add(selector.group());
            }
        }
        return never;
    }

    /** Adds the data attributes of the tags of {@code html} with the values written in it, those of an expression included. */
    private static void addAttributesOfMarkup(Map<String, Set<String>> given, String html) {
        Matcher tag = HTML_TAG.matcher(HTML_COMMENT.matcher(html).replaceAll(""));
        while (tag.find()) {
            Matcher attribute = HTML_ATTRIBUTE.matcher(tag.group(1));
            while (attribute.find()) {
                String name = attribute.group(1);
                String value = attribute.group(2) == null ? "" : attribute.group(2);
                if (name.startsWith("data-")) {
                    give(given, name, Stream.of(value));
                } else if (name.startsWith("th:data-")) {
                    give(given, name.substring("th:".length()), literalsOf(value));
                } else if ("th:attr".equals(name)) {
                    TH_ATTR_DATA.matcher(value).results()
                            .forEach(found -> give(given, found.group(1), literalsOf(found.group(2))));
                }
            }
        }
    }

    /** Adds the data attributes that {@code js} sets, with the texts among the values; reading one gives nothing. */
    private static void addAttributesOfScript(Map<String, Set<String>> given, String js) {
        String code = JS_LINE_COMMENT.matcher(js).replaceAll("");
        JS_DATASET_WRITE.matcher(code).results().forEach(found -> give(given,
                "data-" + found.group(1).replaceAll("([A-Z])", "-$1").toLowerCase(Locale.ROOT), textsOf(found.group(2))));
        JS_ATTRIBUTE_WRITE.matcher(code).results().forEach(found -> give(given, found.group(1), textsOf(found.group(2))));
    }

    private static void give(Map<String, Set<String>> given, String name, Stream<String> values) {
        values.forEach(given.computeIfAbsent(name, _ -> new TreeSet<>())::add);
    }

    /** The texts of a Thymeleaf expression, without those it only compares with. */
    private static Stream<String> literalsOf(String expression) {
        return SINGLE_QUOTED.matcher(TH_COMPARISON.matcher(expression).replaceAll("")).results().map(found -> found.group(1));
    }

    /** The texts of a JavaScript expression, without those it only compares with. */
    private static Stream<String> textsOf(String expression) {
        return JS_STRING.matcher(JS_COMPARISON.matcher(expression).replaceAll("")).results().map(found -> found.group(1));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7036")
    @Test
    @DisplayName("every style sheet but the tokens takes its colors, shadows and scrims from the design tokens: no hex color "
            + "and no color function or color name of its own, so that the dark theme changes them too")
    void onlyTheTokensHoldColors() throws IOException {
        List<String> hardcodedColors = new ArrayList<>();
        for (String name : LAYER_FILES.subList(1, LAYER_FILES.size())) {
            colorLiterals(stripComments(read(CSS_DIR.resolve(name)))).forEach(found -> hardcodedColors.add(name + ": " + found));
        }
        assertThat(hardcodedColors).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7037")
    @Test
    @DisplayName("the check for colors of their own finds every way to write one, and no property name, token or system color")
    void theColorCheckKnowsEveryNotation() {
        for (String value : List.of("#fff", "WHITE", "rgb(1 2 3)", "oklch(70% 0.1 200)", "lab(50% 0 0)", "hwb(0 0% 0%)",
                "color(display-p3 1 0 0)", "1px solid red", "color-mix(in srgb, var(--accent), black)",
                "color-mix(in srgb, var(--accent), var(--bg-surface))")) {
            assertThat(colorLiterals(".a { border: " + value + "; }")).as(value).hasSize(1);
        }
        assertThat(colorLiterals(".white { white-space: nowrap; color: var(--white); background: transparent; "
                + "border-color: currentColor; outline: 2px solid Highlight; }")).isEmpty();
    }

    /** The declarations of {@code css} that hold a color of their own. */
    private static List<String> colorLiterals(String css) {
        List<String> found = new ArrayList<>();
        for (Rule rule : rules(css)) {
            for (String declaration : rule.body().split(";")) {
                String value = declaration.substring(declaration.indexOf(':') + 1);
                boolean named = Stream.of(value.toLowerCase(Locale.ROOT).split("[^a-z0-9-]+")).anyMatch(NAMED_COLORS::contains);
                if (named || COLOR_LITERAL.matcher(value).find()) {
                    found.add(rule.selector() + " {" + declaration.strip() + "}");
                }
            }
        }
        return found;
    }

    /** The rules of {@code css} (without comments), those inside a layer or a media query too. */
    private static List<Rule> rules(String css) {
        return RULE.matcher(css).results()
                .map(found -> new Rule(found.group(1).strip().replaceAll("\\s+", " "), found.group(2))).toList();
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7038")
    @Test
    @DisplayName("a style for the current item of a class (aria-current, the forced-colors one included) names the value "
            + "the templates give that class: a style for \"page\" on items marked \"true\" never applies")
    void currentItemStylesNameTheValueTheTemplatesUse() throws IOException {
        List<String> templates = new ArrayList<>();
        try (Stream<Path> files = Files.list(TEMPLATES_DIR)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".html")).toList()) {
                templates.add(HTML_COMMENT.matcher(read(file)).replaceAll(""));
            }
        }
        Set<String> styles = new TreeSet<>();
        for (String name : LAYER_FILES) {
            styles.addAll(currentItemStyles(stripComments(read(CSS_DIR.resolve(name)))));
        }
        assertThat(styles).as("styles of current items").contains(".count-pill=true", ".tab-btn=page", ".view-switch .button=page",
                ".version-kinds .button=page", ".bottom-nav-item=");
        assertThat(styles.stream().filter(style -> templates.stream().noneMatch(html -> isMarked(html, style)))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8019")
    @Test
    @DisplayName("the check of current items reads a tag to its end, tells the items of one row of links from those of another, and "
            + "reads a style that names no value")
    void theCurrentItemCheckKnowsItsRow() {
        assertThat(currentItemStyles("""
                :is(.tab, .row .button)[aria-current="page"], .item[aria-current]:focus-visible { color: Highlight; }
                """)).containsExactlyInAnyOrder(".tab=page", ".row .button=page", ".item=");
        String html = """
                <a class="tab" th:if="${count > 0}" th:attr="aria-current=${x} ? 'page'">Tab</a>
                <nav class="row"><a class="button">One</a></nav><nav class="other"><a class="button" aria-current="page">Two</a></nav>
                """;
        assertThat(isMarked(html, ".tab=page")).isTrue();
        assertThat(isMarked(html, ".tab=")).isTrue();
        assertThat(isMarked(html, ".tab=true")).isFalse();
        assertThat(isMarked(html, ".other .button=page")).isTrue();
        assertThat(isMarked(html, ".row .button=page")).as("the current link is in the other row").isFalse();
    }

    /** The styles for a current item that end in a class: the class, with the one around it, and the value of aria-current. */
    private static Set<String> currentItemStyles(String css) {
        Set<String> styles = new TreeSet<>();
        for (Rule rule : rules(css)) {
            for (String selector : choices(rule.selector(), IS)) {
                CURRENT_STYLE.matcher(selector).results().forEach(found -> styles.add(
                        Objects.requireNonNullElse(found.group(1), "") + found.group(2) + "="
                                + Objects.requireNonNullElse(found.group(3), "")));
            }
        }
        return styles;
    }

    /** Whether a tag of {@code html} has the class of {@code style} (inside the one around it) and its value of aria-current. */
    private static boolean isMarked(String html, String style) {
        String value = style.substring(style.indexOf('=') + 1);
        List<String> classes = List.of(style.substring(0, style.indexOf('=')).split(" "));
        if (classes.size() > 1) {
            return HTML_TAG.matcher(html).results().filter(tag -> hasClass(tag.group(), classes.getFirst())).anyMatch(tag -> {
                String name = tag.group().substring(1).split("[\\s>]", 2)[0];
                int end = html.indexOf("</" + name + ">", tag.end());
                return end > 0 && isMarked(html.substring(tag.end(), end), classes.getLast() + "=" + value);
            });
        }
        return HTML_TAG.matcher(html).results().map(MatchResult::group).filter(tag -> hasClass(tag, classes.getFirst()))
                .anyMatch(tag -> value.isEmpty() ? tag.contains("aria-current=")
                        : tag.contains("aria-current=\"" + value + "\"") || tag.matches("(?s).*aria-current=[^\"]*'" + value + "'.*"));
    }

    private static boolean hasClass(String tag, String cls) {
        return HTML_CLASS_ATTR.matcher(tag).results().flatMap(found -> Stream.of(found.group(1).split("\\s+")))
                .anyMatch(cls.substring(1)::equals);
    }

    /** The classes the style sheets define that no template or script uses, beside those of the grid. */
    private static Set<String> unusedClasses(Set<String> defined, Set<String> used, Set<String> tabulatorClasses) {
        Set<String> unused = new TreeSet<>();
        for (String cls : defined) {
            if (!used.contains(cls) && !tabulatorClasses.contains(cls)) {
                unused.add(cls);
            }
        }
        return unused;
    }

    private static void verifyThemeContrast(String theme, Map<String, String> tokens, List<String> failures) {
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

        checkContrast(theme, "text", 4.5, textPairs, tokens, failures);

        List<String[]> uiPairs = List.of(
                new String[]{"--sidebar-focus-ring", "--bg-sidebar"},
                new String[]{"--sidebar-focus-ring", "--sidebar-hover"},
                new String[]{"--sidebar-focus-ring", "--sidebar-active"},
                new String[]{"--border-control", "--bg-surface"},
                new String[]{"--border-control", "--bg-canvas"},
                new String[]{"--focus-ring", "--bg-surface"},
                new String[]{"--focus-ring", "--bg-canvas"},
                new String[]{"--success-border", "--bg-surface"},
                new String[]{"--warning-border", "--bg-surface"},
                new String[]{"--danger-border", "--bg-surface"},
                new String[]{"--info-border", "--bg-surface"},
                new String[]{"--neutral-border", "--bg-surface"},
                new String[]{"--success-dot", "--success-bg"},
                new String[]{"--success-dot", "--bg-surface"},
                new String[]{"--success-dot", "--bg-surface-subtle"},
                new String[]{"--warning-dot", "--warning-bg"},
                new String[]{"--warning-dot", "--bg-canvas"},
                new String[]{"--warning-dot", "--bg-surface"},
                new String[]{"--warning-dot", "--bg-surface-subtle"},
                new String[]{"--warning-dot", "--bg-surface-hover"},
                new String[]{"--danger-dot", "--danger-bg"},
                new String[]{"--info-dot", "--info-bg"},
                new String[]{"--neutral-dot", "--neutral-bg"},
                new String[]{"--toggle-thumb", "--toggle-track-off"},
                new String[]{"--toggle-thumb-on", "--accent"},
                new String[]{"--toggle-track-off", "--bg-surface"},
                new String[]{"--toggle-track-off", "--bg-surface-subtle"},
                new String[]{"--toggle-track-off", "--bg-surface-hover"});

        checkContrast(theme, "UI", 3.0, uiPairs, tokens, failures);
    }

    /** The tokens of the light and of the dark theme, which takes over those it does not change. */
    private static Map<String, Map<String, String>> tokensOfThemes() throws IOException {
        String tokens = stripComments(read(CSS_DIR.resolve("tokens.css")));
        Map<String, String> light = parseBlockTokens(tokens, ":root {");
        Map<String, String> dark = new LinkedHashMap<>(light);
        dark.putAll(parseBlockTokens(tokens, ":root[data-theme=\"dark\"] {"));
        Map<String, Map<String, String>> themes = new LinkedHashMap<>();
        themes.put("light", light);
        themes.put("dark", dark);
        return themes;
    }

    private static boolean isColor(String value) {
        return value.startsWith("#") || value.startsWith("rgb");
    }

    /**
     * Adds a failure for each pair (foreground token, background token) whose contrast is below {@code minimum}. A translucent
     * background is taken on each of the surfaces it can lie on: the page, a card, a shaded box, a row under the pointer and a
     * selected row (which is translucent itself and lies on a card).
     */
    private static void checkContrast(String theme, String kind, double minimum, List<String[]> pairs,
            Map<String, String> tokens, List<String> failures) {
        for (String[] pair : pairs) {
            for (String under : List.of("--bg-canvas", "--bg-surface", "--bg-surface-subtle", "--bg-surface-hover", "--accent-soft")) {
                assertThat(tokens).as(theme + " tokens").containsKeys(pair[0], pair[1], under);
                Rgb card = parseRgb(tokens.get("--bg-surface"), new Rgb(255, 255, 255));
                Rgb bg = parseRgb(tokens.get(pair[1]), parseRgb(tokens.get(under), card));
                double ratio = contrastRatio(parseRgb(tokens.get(pair[0]), bg), bg);
                if (ratio < minimum) {
                    failures.add(String.format(Locale.ROOT, "%s %s contrast %s on %s over %s = %.2f (< %.1f)",
                            theme, kind, pair[0], pair[1], under, ratio, minimum));
                }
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
            // the last declaration of a block needs no semicolon
            int semi = body.indexOf(';', pos) < 0 ? body.length() : body.indexOf(';', pos);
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

    private record Rule(String selector, String body) {
    }

    /**
     * The color or the background that a rule gives the elements of one selector: the design tokens in it (none when it shows
     * what is around the element), and its rank, by which the higher one wins.
     */
    private record Paint(String property, String selector, List<Set<String>> path, long rank, List<String> tokens) {

        /** Whether this selector selects every element that a selector with the path {@code other} selects. */
        private boolean appliesTo(List<Set<String>> other) {
            int at = other.size() - 1;
            if (!other.get(at).containsAll(path.getLast())) {
                return false;
            }
            for (Set<String> outer : path.subList(0, path.size() - 1).reversed()) {
                do {
                    at--;
                } while (at >= 0 && !other.get(at).containsAll(outer));
                if (at < 0) {
                    return false;
                }
            }
            return true;
        }
    }
}
