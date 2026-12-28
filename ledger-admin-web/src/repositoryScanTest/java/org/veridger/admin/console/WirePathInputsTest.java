// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
 * marked on the page or told in the alert with the label that the reader sees.
 */
@VeridgerKind("UNIT")
class WirePathInputsTest {

    private static final Path MODULES = Path.of("..");
    /** A path as the first argument of a check, before the reason of a failure, and as the name of a text rule. */
    private static final Pattern CHECKED = Pattern.compile(
            "\\b(?:parse|checkedName|required|optional|text|normalize)\\(\\s*\"([a-z]\\w*)\"");
    private static final Pattern FAILED = Pattern.compile("\"([a-z]\\w*)\",\\s*ValidationReason\\.");
    private static final Pattern RULE = Pattern.compile("TextRule\\.([A-Z_]+)\\.(?:required|optional)\\(\\s*(?!\\s*(?:\"|field,))");
    private static final Pattern SLOT = Pattern.compile("CodeAttributeSlot\\.column\\(|slot\\.column\\(\\)");

    private static final AdminProblems PROBLEMS = problems();

    /**
     * The controller, its maps of inputs, its templates, the classes that check the form, and the paths that no reader types:
     * a button or a script sends them, or only a tool of the MCP server.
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
        return Stream.of(
                Arguments.of("CodesController", List.of(CodesController.CODE_INPUTS), List.of("codes"),
                        List.of(admin + "CommonCodeService", model + "CommonCode"), Set.of()),
                Arguments.of("ProjectAttributesController", List.of(ProjectAttributesController.INPUTS), List.of("project-attributes"),
                        List.of(admin + "ProjectAttributeService", model + "ProjectAttrDef"), Set.of()),
                Arguments.of("ProjectsController", List.of(ProjectsController.ADD_INPUTS, ProjectsController.EDIT_INPUTS),
                        List.of("projects"), List.of(admin + "ProjectService", model + "Project", model + "ProjectAttrInput",
                                value + "ProjectId", value + "ProjectCode"), Set.of()),
                Arguments.of("GrantsController", List.of(GrantsController.AUTHOR_INPUTS, GrantsController.SYNC_INPUTS,
                                GrantsController.ALIAS_INPUTS, GrantsController.PRESET_INPUTS),
                        List.of("grants"), List.of(admin + "GrantService", admin + "GrantPresetService",
                                admin + "SessionAliasService"), Set.of()),
                Arguments.of("OAuthClientsController", List.of(OAuthClientsController.CLIENT_INPUTS, OAuthClientsController.EDIT_INPUTS,
                                OAuthClientsController.CONFIRM_INPUTS, OAuthClientsController.TOKEN_POLICY_INPUTS,
                                OAuthClientsController.SETTING_INPUTS, OAuthClientsController.RETIRE_KEY_INPUTS,
                                OAuthClientsController.ROTATE_KEY_INPUTS,
                                OAuthClientsController.REVOKE_ALL_INPUTS), List.of("oauth"),
                        List.of(oauth + "OAuthAdminService", oauth + "OAuthScreens", oauth + "OAuthSettingService",
                                oauth + "OAuthTokenPolicyService", oauth + "OAuthKeyAdminService", model + "OAuthClient",
                                model + "OAuthSetting", value + "OAuthTokenLifetimes"),
                        Set.of()),
                Arguments.of("ProjectCiController", List.of(ProjectCiController.TOKEN_INPUTS, ProjectCiController.TRUST_INPUTS),
                        List.of("project-ci"), List.of(ci + "CiTokenService", ci + "OidcTrustService", ci + "ProjectCiScreens"),
                        Set.of("ci_token", "oidc_trust")),
                Arguments.of("TestsController", List.of(TestsController.CASE_INPUTS),
                        List.of("tests-case-new", "tests-case", "fragments"), List.of(write + "TestCaseSaveOperation"),
                        Set.of("milestones")),
                Arguments.of("MilestonesController", List.of(MilestonesController.INPUTS), List.of("milestones", "milestone-parts"),
                        List.of(admin + "MilestoneService"),
                        Set.of("entity", "id", "move_after_id", "move_before_id", "move_to")),
                Arguments.of("MilestoneWorkspaceController", List.of(MilestonesController.INPUTS,
                                MilestoneWorkspaceController.ITEM_INPUTS, MilestoneWorkspaceController.CARRY_OVER_INPUTS),
                        List.of("milestone-workspace", "milestone-parts"),
                        List.of(admin + "MilestoneService", write + "ConsoleTestCaseOperation"),
                        Set.of("entity", "id", "move_after_id", "move_before_id", "move_to", "toMilestoneId")),
                Arguments.of("SessionsController", List.of(SessionsController.POLICY_INPUTS), List.of("sessions"),
                        List.of(admin + "SessionScreens", admin + "AdminSessionService"), Set.of()),
                Arguments.of("OAuthAuthorizeController", List.of(OAuthAuthorizeController.CONSENT_INPUTS,
                                OAuthAuthorizeController.PRESET_INPUTS), List.of("oauth-consent"),
                        List.of(oauth + "OAuthConsentService", oauth + "OAuthConsentScreens", oauth + "AuthorizeRequests",
                                admin + "GrantPresetService"),
                        Set.of("authorize", "handoff", "oauth", "presetId")),
                Arguments.of("TestsController specifications", List.of(TestsController.SPEC_INPUTS), List.of("tests-case", "fragments"),
                        List.of(write + "TestLinkOperation"),
                        Set.of("action", "entity", "item", "kind", "link_no", "milestone", "milestone_id", "mode", "pattern")),
                Arguments.of("TestsController tags", List.of(TestsController.TAG_INPUTS), List.of("tests-cases"),
                        List.of(write + "TestTagOperation", write + "ConsoleTestService"),
                        Set.of("action", "from_milestone_id", "milestone_id", "to_milestone_id")),
                Arguments.of("WorkRulesController", List.of(WorkRulesController.DRAFT_INPUTS, WorkRulesController.PUBLISH_INPUTS,
                                WorkRulesController.DECISION_INPUTS, WorkRulesController.ALL_PROJECTS_INPUTS,
                                WorkRulesController.LINK_INPUTS, WorkRulesController.ORDER_INPUTS,
                                WorkRulesController.SET_INPUTS, WorkRulesController.RENAME_INPUTS),
                        List.of("project-rules", "rule-sets", "rule-set-detail", "rule-fragments"),
                        List.of(admin + "WorkRuleScreens", rules + "WorkRuleDraftService", rules + "WorkRulePublishService",
                                rules + "WorkRuleSetService", rule + "WorkRuleText", rule + "WorkRulePhase",
                                rule + "WorkRuleSetCode"),
                        Set.of("collect", "confirm", "content", "expectedName", "sort_order", "target_rule_id")),
                Arguments.of("ReviewsController", List.of(ReviewsController.INPUTS), List.of("review-guidelines"),
                        List.of(admin + "ReviewGuidelineService", admin + "ReviewScreens"), Set.of("show")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7084")
    @ParameterizedTest
    @MethodSource("forms")
    @DisplayName("every wire path that the checks behind a form can name is an input that the page marks, or has a label or a "
            + "sentence of its own for the alert")
    void everyPathOfAFormIsMarkedOrNamed(String controller, List<Map<String, String>> maps, List<String> templates,
            List<String> sources, Set<String> notTyped) throws IOException {
        Map<String, String> inputs = new TreeMap<>();
        maps.forEach(inputs::putAll);
        Set<String> paths = new TreeSet<>();
        for (String source : sources) {
            paths.addAll(paths(Files.readString(MODULES.resolve(source + ".java"), StandardCharsets.UTF_8)));
        }
        assertThat(paths).as("paths found in the checks of %s", controller).hasSizeGreaterThan(2);

        StringBuilder pages = new StringBuilder();
        for (String template : templates) {
            pages.append(Files.readString(Path.of("src/main/resources/templates", template + ".html"), StandardCharsets.UTF_8));
        }
        String page = pages.toString();
        assertThat(paths).filteredOn(path -> !inputs.containsKey(path) && !named(path) && !sentByThePage(page, path))
                .as("paths without an input that the reader can correct").containsExactlyInAnyOrderElementsOf(notTyped);
        assertThat(Set.copyOf(inputs.values())).allSatisfy(input -> assertThat(marks(page, input))
                .as("%s show the sentence of the input %s", templates, input).isTrue());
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

    /** Whether the page has the value in hidden inputs only: the reader cannot correct it. */
    private static boolean sentByThePage(String page, String path) {
        Matcher word = Pattern.compile("_(\\w)").matcher(path);
        String name = word.replaceAll(found -> found.group(1).toUpperCase(Locale.ROOT));
        List<String> tags = Pattern.compile("<(?:input|select|textarea)\\b(?:[^>\"]|\"[^\"]*\")*>").matcher(page).results()
                .map(MatchResult::group).filter(tag -> tag.contains(" name=\"" + name + "\"")).toList();
        return !tags.isEmpty() && tags.stream().allMatch(tag -> tag.contains("type=\"hidden\""));
    }

    private static boolean marks(String page, String input) {
        return page.contains("inputError('" + input + "'") || page.contains("textField('" + input + "'")
                || page.contains("containsKey('" + input + "')")
                || page.contains("containsKey(attrErrors, '" + input + "')")
                || input.startsWith("atrb") && page.contains("fieldErrors.get(f.column())");
    }

    private static AdminProblems problems() {
        ResourceBundleMessageSource messages = new ResourceBundleMessageSource();
        messages.setBasenames("messages/admin", "messages/ledger-reasons");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        return new AdminProblems(messages, new JdkIdGenerator());
    }
}
