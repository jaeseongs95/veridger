// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.util.JdkIdGenerator;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.web.AdminProblems;
import org.veridger.admin.web.ScriptSource;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.CodeAttributeSlot;

/**
 * Compares the wire paths that the checks behind a form name with the inputs that its controller maps: every one of them is
 * marked on the screen or told in the alert with the label that the reader sees.
 */
@VeridgerKind("UNIT")
class WirePathInputsTest {

    private static final Path MODULES = Path.of("..");
    private static final Path SCREENS = Path.of("frontend", "src");
    /** A block or line comment of a TypeScript source; a "//" after a colon is that of an address. */
    private static final Pattern COMMENT = Pattern.compile("/\\*(?s:.*?)\\*/|(?<![:\\\\])//[^\\n]*");
    /** Where a screen starts to say what it sends without an input: hidden fields, the fields of a button, or a request. */
    private static final Pattern SENT = Pattern.compile(
            "(?<![\\w$.])(?:(?:hidden|fields|send)\\s*(?::|=\\{)|(?:router\\.post|postOnce|unlink|useSaveForm)(?=\\())");
    /** A key or a shorthand of an object, and the first member of a pair such as {@code ["state", value]}. */
    private static final Pattern KEY = Pattern.compile("(?<=[{,])\\s*+([A-Za-z_]\\w*+)\\s*+(?=[:,}])|\\[\\s*+\"(\\w++)\",");
    private static final Pattern WORD = Pattern.compile("(?<![.\\w$])[A-Za-z_]\\w*+");
    /** A look-up of an error by a name that the screen has in a variable. */
    private static final Pattern BY_VARIABLE = Pattern.compile(
            "(?:\\berror\\(\\s*+(?:[\\w.]+\\s*+\\?\\?\\s*+)?+|\\bfieldErrors\\??\\.\\[)(?:name|field)\\b(?!\\.)");
    private static final Pattern HELPER = Pattern.compile("const (\\w+) = \\(\\s*+(?:name|field)\\b");
    /** A path as the first argument of a check, before the reason of a failure, and as the name of a text rule. */
    private static final Pattern CHECKED = Pattern.compile(
            "\\b(?:parse|checkedName|required|optional|text|normalize)\\(\\s*\"([a-z]\\w*)\"");
    private static final Pattern FAILED = Pattern.compile("\"([a-z]\\w*)\",\\s*ValidationReason\\.");
    private static final Pattern RULE = Pattern.compile("TextRule\\.([A-Z_]+)\\.(?:required|optional)\\(\\s*(?!\\s*(?:\"|field,))");
    private static final Pattern SLOT = Pattern.compile("CodeAttributeSlot\\.column\\(|slot\\.column\\(\\)");

    private static final AdminProblems PROBLEMS = problems();

    /**
     * The controller, its maps of inputs, the screens that draw its forms, the classes that check the form, and the paths that no reader types:
     * the server sends them with the page, a
     * button or an address sends them, or only a tool of the MCP server.
     */
    static Stream<Arguments> forms() {
        String admin = "ledger-application/src/main/java/org/veridger/application/admin/";
        String model = "ledger-domain/src/main/java/org/veridger/domain/model/";
        String value = "ledger-domain/src/main/java/org/veridger/domain/value/";
        String oauth = "ledger-application/src/main/java/org/veridger/application/oauth/";
        String ci = "ledger-application/src/main/java/org/veridger/application/ci/";
        String write = "ledger-application/src/main/java/org/veridger/application/write/";
        String rules = "ledger-application/src/main/java/org/veridger/application/workrule/";
        String rule = "ledger-domain/src/main/java/org/veridger/domain/workrule/";
        String pages = "pages/";
        String shared = "pages/shared/";
        String parts = "pages/parts/";
        return Stream.of(
                Arguments.of("CodesController", List.of(CodesController.CODE_INPUTS), List.of(shared + "codes.tsx",
                        pages + "phone/codes.tsx", parts + "codes"),
                        List.of(admin + "CommonCodeService", model + "CommonCode"), Set.of()),
                Arguments.of("ProjectAttributesController", List.of(ProjectAttributesController.INPUTS),
                        List.of(shared + "project-attributes.tsx", parts + "projects/definition.tsx"),
                        List.of(admin + "ProjectAttributeService", model + "ProjectAttrDef"), Set.of()),
                Arguments.of("ProjectsController", List.of(ProjectsController.ADD_INPUTS, ProjectsController.EDIT_INPUTS),
                        List.of(shared + "projects.tsx", parts + "projects/forms.tsx"), List.of(admin + "ProjectService",
                        model + "Project", model + "ProjectAttrInput",
                                value + "ProjectId", value + "ProjectCode"), Set.of()),
                Arguments.of("GrantsController", List.of(GrantsController.AUTHOR_INPUTS, GrantsController.SYNC_INPUTS,
                                GrantsController.ALIAS_INPUTS, GrantsController.PRESET_INPUTS),
                        List.of(parts + "grants", pages + "desktop/grants.tsx", pages + "tablet/grants.tsx",
                        pages + "phone/grants.tsx"), List.of(admin + "GrantService", admin + "GrantPresetService",
                                admin + "SessionAliasService"), Set.of()),
                Arguments.of("OAuthClientsController", List.of(OAuthClientsController.CLIENT_INPUTS,
                        OAuthClientsController.EDIT_INPUTS,
                                OAuthClientsController.CONFIRM_INPUTS, OAuthClientsController.TOKEN_POLICY_INPUTS,
                                OAuthClientsController.SETTING_INPUTS, OAuthClientsController.RETIRE_KEY_INPUTS,
                                OAuthClientsController.ROTATE_KEY_INPUTS,
                                OAuthClientsController.REVOKE_ALL_INPUTS), List.of(shared + "oauth.tsx", parts + "oauth"),
                        List.of(oauth + "OAuthAdminService", oauth + "OAuthScreens", oauth + "OAuthSettingService",
                                oauth + "OAuthTokenPolicyService", oauth + "OAuthKeyAdminService", model + "OAuthClient",
                                model + "OAuthSetting", value + "OAuthTokenLifetimes"),
                        Set.of()),
                Arguments.of("ProjectCiController", List.of(ProjectCiController.TOKEN_INPUTS, ProjectCiController.TRUST_INPUTS),
                        List.of(shared + "project-ci.tsx", parts + "ci"), List.of(ci + "CiTokenService", ci + "OidcTrustService",
                        ci + "ProjectCiScreens"),
                        Set.of("ci_token", "oidc_trust")),
                Arguments.of("TestsController", List.of(TestsController.CASE_INPUTS),
                        List.of(shared + "tests-case-new.tsx", shared + "tests-case.tsx", parts + "tests/case-fields.tsx",
                        parts + "tests/case-forms.tsx", parts + "tests/case-links.tsx", parts + "tests/tag-picker.tsx"),
                        List.of(write + "TestCaseSaveOperation"),
                        Set.of("id", "milestones")),
                Arguments.of("MilestonesController", List.of(MilestonesController.INPUTS), List.of(shared + "milestones.tsx",
                        parts + "milestones"),
                        List.of(admin + "MilestoneService"),
                        Set.of("entity", "id", "move_after_id", "move_before_id", "move_to")),
                Arguments.of("MilestoneWorkspaceController", List.of(MilestonesController.INPUTS,
                                MilestoneWorkspaceController.ITEM_INPUTS, MilestoneWorkspaceController.CARRY_OVER_INPUTS),
                        List.of(shared + "milestone-workspace.tsx", parts + "milestone-workspace", parts + "milestones"),
                        List.of(admin + "MilestoneService", write + "ConsoleTestCaseOperation"),
                        Set.of("entity", "id", "move_after_id", "move_before_id", "move_to", "toMilestoneId")),
                Arguments.of("SessionsController", List.of(SessionsController.POLICY_INPUTS), List.of(shared + "sessions.tsx"),
                        List.of(admin + "SessionScreens", admin + "AdminSessionService"), Set.of()),
                Arguments.of("OAuthAuthorizeController", List.of(OAuthAuthorizeController.CONSENT_INPUTS,
                                OAuthAuthorizeController.PRESET_INPUTS), List.of(shared + "oauth-consent.tsx",
                        parts + "oauth/consent-actions.tsx", parts + "oauth/consent-projects.tsx"),
                        List.of(oauth + "OAuthConsentService", oauth + "OAuthConsentScreens", oauth + "AuthorizeRequests",
                                admin + "GrantPresetService"),
                        Set.of("authorize", "handoff", "oauth", "presetId")),
                Arguments.of("TestsController specifications", List.of(TestsController.SPEC_INPUTS),
                        List.of(shared + "tests-case.tsx", parts + "tests/case-links.tsx"),
                        List.of(write + "TestLinkOperation"),
                        Set.of("action", "entity", "item", "kind", "milestone", "milestone_id", "mode", "pattern")),
                Arguments.of("TestsController tags", List.of(TestsController.TAG_INPUTS), List.of(shared + "tests-cases.tsx",
                        parts + "tests/tags-dialog.tsx"),
                        List.of(write + "TestTagOperation", write + "ConsoleTestService"),
                        Set.of("action", "from_milestone_id", "milestone_id", "to_milestone_id")),
                Arguments.of("WorkRulesController", List.of(WorkRulesController.DRAFT_INPUTS, WorkRulesController.PUBLISH_INPUTS,
                                WorkRulesController.DECISION_INPUTS, WorkRulesController.ALL_PROJECTS_INPUTS,
                                WorkRulesController.LINK_INPUTS, WorkRulesController.ORDER_INPUTS,
                                WorkRulesController.SET_INPUTS, WorkRulesController.RENAME_INPUTS),
                        List.of(shared + "project-rules.tsx", shared + "rule-sets.tsx", shared + "rule-set-detail.tsx",
                        parts + "rules"),
                        List.of(admin + "WorkRuleScreens", rules + "WorkRuleDraftService", rules + "WorkRulePublishService",
                                rules + "WorkRuleSetService", rule + "WorkRuleText", rule + "WorkRulePhase",
                                rule + "WorkRuleSetCode"),
                        Set.of("confirm", "content", "expectedName", "sort_order", "target_rule_id")),
                Arguments.of("ReviewsController", List.of(ReviewsController.INPUTS), List.of(shared + "review-guidelines.tsx",
                        parts + "records/guidelines-form.tsx"),
                        // the list of the reviews is narrowed by its address: what it shows, the kind of record and the search
                        List.of(admin + "ReviewGuidelineService", admin + "ReviewScreens"), Set.of("kind", "q", "show")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7084")
    @ParameterizedTest
    @MethodSource("forms")
    @DisplayName("every wire path that the checks behind a form can name is an input that the page marks, or has a label or a "
            + "sentence of its own for the alert")
    void everyPathOfAFormIsMarkedOrNamed(String controller, List<Map<String, String>> maps, List<String> screens,
            List<String> sources, Set<String> notTyped) throws IOException {
        Map<String, String> inputs = new TreeMap<>();
        maps.forEach(inputs::putAll);
        Set<String> paths = new TreeSet<>();
        for (String source : sources) {
            paths.addAll(paths(Files.readString(MODULES.resolve(source + ".java"), StandardCharsets.UTF_8)));
        }
        assertThat(paths).as("paths found in the checks of %s", controller).hasSizeGreaterThan(2);

        List<String> code = read(screens);
        assertThat(paths).filteredOn(path -> !inputs.containsKey(path) && !named(path) && !sentByThePage(code, path))
                .as("paths without an input that the reader can correct").containsExactlyInAnyOrderElementsOf(notTyped);
        assertThat(Set.copyOf(inputs.values())).allSatisfy(input -> assertThat(marks(code, input))
                .as("%s show the sentence of the input %s", screens, input).isTrue());
    }

    /** The code of every screen file named, or under a named folder, without its comments. */
    private static List<String> read(List<String> screens) throws IOException {
        List<String> code = new ArrayList<>();
        for (String screen : screens) {
            try (Stream<Path> files = Files.walk(SCREENS.resolve(screen))) {
                for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                    code.add(COMMENT.matcher(Files.readString(file, StandardCharsets.UTF_8)).replaceAll(" "));
                }
            }
        }
        return code;
    }

    private static Set<String> paths(String source) {
        String code = new ScriptSource(source).withoutComments();
        Set<String> paths = new TreeSet<>();
        CHECKED.matcher(code).results().forEach(found -> paths.add(found.group(1)));
        FAILED.matcher(code).results().forEach(found -> paths.add(found.group(1)));
        RULE.matcher(code).results().forEach(found -> paths.add(found.group(1).toLowerCase(Locale.ROOT)));
        if (SLOT.matcher(code).find()) {
            for (int slot = 1; slot <= CodeAttributeSlot.SLOTS; slot++) {
                paths.add(CodeAttributeSlot.column(slot));
            }
        }
        return paths;
    }

    /** Whether the alert names the input of {@code path}: it does not call the value one that the page sent by itself. */
    private static boolean named(String path) {
        return Stream.of(ValidationReason.REQUIRED, ValidationReason.MUST_MATCH).anyMatch(reason -> {
            String shown = PROBLEMS.unmarkedMessage(ValidationException.invalid(path, reason, "x"), _ -> false, Locale.ENGLISH);
            return !shown.startsWith("A value that this page sends by itself");
        });
    }

    /** Whether the screens send the value without an input that the reader can change. */
    private static boolean sentByThePage(List<String> screens, String path) {
        Matcher word = Pattern.compile("_(\\w)").matcher(path);
        String name = word.replaceAll(found -> found.group(1).toUpperCase(Locale.ROOT));
        Pattern bound = Pattern.compile("\\b(?:bind|check)\\(\"" + name + "\"\\)");
        if (screens.stream().anyMatch(screen -> bound.matcher(screen).find())) {
            return false;
        }
        Pattern hiddenInput = Pattern.compile("<input\\b[^<>]*type=\"hidden\"[^<>]*\\bname=\"" + name + "\"");
        return screens.stream().anyMatch(screen -> hiddenInput.matcher(screen).find() || sentKeys(screen).contains(name));
    }

    /** The keys of what the screen sends without an input, also through the constants that those expressions name. */
    private static Set<String> sentKeys(String screen) {
        Set<String> keys = new TreeSet<>();
        SENT.matcher(screen).results().forEach(start -> {
            String sent = expression(screen, start.end());
            addKeys(sent, keys);
            WORD.matcher(sent).results().map(MatchResult::group).distinct().forEach(constant -> Pattern
                    .compile("\\bconst " + constant + "\\b").matcher(screen).results()
                    .forEach(declared -> addKeys(expression(screen, declared.end()), keys)));
        });
        return keys;
    }

    private static void addKeys(String code, Set<String> keys) {
        KEY.matcher(code).results().forEach(key -> keys.add(key.group(1) != null ? key.group(1) : key.group(2)));
    }

    /** The text from {@code from} to the comma, semicolon or closing bracket that ends the expression there. */
    private static String expression(String code, int from) {
        int depth = 0;
        for (int at = from; at < code.length(); at++) {
            char c = code.charAt(at);
            if (depth == 0 && (c == ',' || c == ';' || c == ')' || c == ']' || c == '}')) {
                return code.substring(from, at);
            }
            depth += switch (c) {
                case '(', '[', '{' -> 1;
                case ')', ']', '}' -> -1;
                default -> 0;
            };
        }
        return code.substring(from);
    }

    /**
     * Whether a screen looks the sentence of {@code input} up: by its name, or by a variable that the same file fills with the
     * name, through a helper of its own, a table of fields, a property of a dialog or the columns of the code attributes.
     */
    private static boolean marks(List<String> screens, String input) {
        String name = Pattern.quote(input);
        Pattern direct = Pattern.compile("\\berror\\(\\s*+\"" + name + "\"|\\bfieldErrors\\??\\." + name + "\\b");
        return screens.stream().anyMatch(screen -> direct.matcher(screen).find()
                || BY_VARIABLE.matcher(screen).find() && HELPER.matcher(screen).results()
                        .anyMatch(helper -> found(screen, "\\b" + helper.group(1) + "\\(\\s*+\"" + name + "\""))
                || found(screen, "\\berror\\([\\w.]+\\s*+\\?\\?\\s*+name\\)") && found(screen, "\\berror:\\s*+\"" + name + "\"")
                || found(screen, "\\berror\\(\\w+\\.name\\)") && found(screen, "\\bname:\\s*+\"" + name + "\"")
                || found(screen, "\\berror\\(field\\)")
                        && screens.stream().anyMatch(other -> found(other, "\\bfield=\"" + name + "\""))
                || input.startsWith("atrb") && found(screen, "\\berror\\(slot\\.column\\)"));
    }

    private static boolean found(String code, String pattern) {
        return Pattern.compile(pattern).matcher(code).find();
    }

    private static AdminProblems problems() {
        ResourceBundleMessageSource messages = new ResourceBundleMessageSource();
        messages.setBasenames("messages/admin", "messages/ledger-reasons");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        return new AdminProblems(messages, new JdkIdGenerator());
    }
}
