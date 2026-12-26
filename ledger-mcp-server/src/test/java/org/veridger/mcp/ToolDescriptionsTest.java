// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PropertyResourceBundle;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.read.DetailService;
import org.veridger.application.read.GetWithDetailsService;
import org.veridger.domain.model.BatchOpKind;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.LifecycleState;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.ToolContract;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TextRule;
import org.veridger.mcp.catalog.ToolCatalog;
import org.veridger.mcp.support.ToolNames;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.veridger.mcp.tool.BatchOp;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.CommonCode;
import org.veridger.mcp.tool.ReadOutputs;

/**
 * what the descriptions say is what the server does. The tests read the message bundles (the English one is the text
 * that reaches the model, the Korean one says the same) and the code constants that the descriptions quote, so they need no
 * database: a rule that a description states changes with the code or fails here.
 */
@VeridgerKind("UNIT")
class ToolDescriptionsTest {

    private static final ResourceBundle EN = bundle("/messages/mcp.properties");
    private static final ResourceBundle KO = bundle("/messages/mcp_ko.properties");

    private static final Pattern TOOL_NAME = Pattern.compile("\\b(?:ledger|artifact)_[a-z][a-z0-9_]*");

    private static ResourceBundle bundle(String path) {
        try (InputStream stream = Objects.requireNonNull(ToolDescriptionsTest.class.getResourceAsStream(path), path)) {
            return new PropertyResourceBundle(stream);
        } catch (IOException unreadable) {
            throw new IllegalStateException(path, unreadable);
        }
    }

    private static String utf8(byte[] bytes) {
        return StandardCharsets.UTF_8.decode(java.nio.ByteBuffer.wrap(bytes)).toString();
    }

    /** The text of a resource of the class path, which must exist. */
    private static String resource(String path) throws IOException {
        try (InputStream stream = Objects.requireNonNull(ToolDescriptionsTest.class.getResourceAsStream(path), path)) {
            return utf8(stream.readAllBytes());
        }
    }

    private static String en(String key) {
        return EN.getString(key);
    }

    private static String ko(String key) {
        return KO.getString(key);
    }

    private static Map<String, Method> toolMethods() {
        Map<String, Method> tools = new LinkedHashMap<>();
        ToolDescriptionFingerprints.productionTools().forEach(
                (name, adapter) -> tools.put(name, ToolDescriptionFingerprints.singleToolMethod(adapter)));
        return tools;
    }

    private static Set<String> argumentNames(String tool) {
        return Arrays.stream(toolMethods().get(tool).getParameters()).map(Parameter::getName)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static Set<String> matches(String regex, String text) {
        Matcher matcher = Pattern.compile(regex).matcher(text);
        Set<String> found = new TreeSet<>();
        while (matcher.find()) {
            found.add(matcher.group(matcher.groupCount() > 0 ? 1 : 0));
        }
        return found;
    }

    private static Set<String> jsonNames(Class<?> record) {
        return Arrays.stream(record.getRecordComponents()).map(RecordComponent::getAccessor)
                .map(accessor -> accessor.getAnnotation(JsonProperty.class)).map(JsonProperty::value)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    // ------------------------------------------------------------------ write tools

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6598")
    @Test
    @DisplayName("MCW-045: creating a task needs purpose and success_condition (they may be empty strings); the descriptions of the tool and of the two fields say so")
    void taskCreationRequiresPurposeAndSuccessCondition() {
        assertThat(en("tool.ledger_task_save")).contains("project_id, title, purpose and success_condition",
                "may be empty strings");
        assertThat(ko("tool.ledger_task_save")).contains("project_id, title, purpose, success_condition", "빈 문자열");
        for (String field : List.of("field.purpose", "field.success_condition")) {
            assertThat(en(field)).as(field).contains("required when creating a task", "may be an empty string");
            assertThat(ko(field)).as(field).contains("작업을 만들 때 필수", "빈 문자열이어도 된다");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6599")
    @Test
    @DisplayName("MCW-045: severity and category are always required to create an issue; the text keeps no 1.x condition on the status")
    void severityAndCategoryAreAlwaysRequired() {
        for (String key : List.of("field.severity", "field.category")) {
            assertThat(en(key)).as(key).contains("Required when creating an issue").doesNotContain("NOT_AN_ISSUE")
                    .doesNotContain("MERGED").doesNotContain("UNRATED");
            assertThat(ko(key)).as(key).contains("이슈를 만들 때 필수").doesNotContain("NOT_AN_ISSUE");
        }
        assertThat(en("tool.ledger_issue_save")).contains("an active category and severity (both always required)");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6600")
    @Test
    @DisplayName("MCW-045: a spec or task with a server-issued ID, and a spec that has children, cannot move to another project; the descriptions say so")
    void projectMoveLimitsAreDescribed() {
        assertThat(en("tool.ledger_spec_save")).contains("<PROJECT_CODE>-S-NNNN", "child specifications", "clear parent_id",
                "spec_update in both projects");
        assertThat(en("tool.ledger_task_save")).contains("<PROJECT_CODE>-T-NNNN", "task_update in both projects");
        assertThat(ko("tool.ledger_spec_save")).contains("<PROJECT_CODE>-S-NNNN", "자식 명세", "parent_id");
        assertThat(ko("tool.ledger_task_save")).contains("<PROJECT_CODE>-T-NNNN");
        assertThat(en("field.project_id")).contains("cannot move", "free text", "<PROJECT_CODE>-S-NNNN",
                "<PROJECT_CODE>-T-NNNN", "child specs");
        assertThat(ko("field.project_id")).contains("옮길 수 없다", "자유 형식", "자식 명세");
        for (String text : List.of(en("tool.ledger_task_save"), ko("tool.ledger_task_save"), en("field.project_id"),
                ko("field.project_id"))) {
            assertThat(text).contains("TEST_SCOPE_REDUCED");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6601")
    @Test
    @DisplayName("MCW-045: the four save tools name ledger_review for a VERIFIED record and explain milestone assignment")
    void saveToolsPointToTheReviewAndTheBatchForMilestones() {
        for (String tool : List.of("tool.ledger_issue_save", "tool.ledger_spec_save", "tool.ledger_task_save",
                "tool.ledger_criterion_save")) {
            assertThat(en(tool)).as(tool).contains("withdraw", "ledger_review",
                    "ledger_projects(include_milestones=true)", "milestone");
            assertThat(ko(tool)).as(tool).contains("ledger_review", "마일스톤");
        }
        assertThat(en("tool.ledger_record_deliverable")).contains("VERIFIED", "ledger_review");
        assertThat(en("tool.ledger_record_case")).contains("VERIFIED", "ledger_review");
        assertThat(ko("tool.ledger_record_deliverable")).contains("VERIFIED", "ledger_review");
        assertThat(ko("tool.ledger_record_case")).contains("VERIFIED", "ledger_review");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6602")
    @Test
    @DisplayName("MCW-045: ledger_batch counts op_index from 1 and the paths of the validation errors from 0; param ops names every kind of operation and the rename and the limit of 200 in total")
    void batchDescriptionsStateTheCounting() {
        assertThat(en("tool.ledger_batch")).contains("details.op_index", "1-based", "0-based ops[i]");
        assertThat(ko("tool.ledger_batch")).contains("details.op_index", "1부터", "0부터", "ops[i]");
        for (String ops : List.of(en("param.ops"), ko("param.ops"))) {
            assertThat(ops).contains(Arrays.stream(BatchOpKind.values()).map(BatchOpKind::token).toArray(String[]::new));
            assertThat(ops).contains("milestone_id", "description", "milestone_update", "milestone_create",
                    "move_before_id", "move_after_id", "move_to").doesNotContain("original_name");
            assertThat(ops).contains(Integer.toString(BatchOpKind.MAX_OPS_PER_BATCH), "1000");
        }
        assertThat(en("param.ops")).contains("in total per direction", "name is the new name");
        assertThat(ko("param.ops")).contains("합쳐 최대 200개", "name이 새 이름");
        assertThat(BatchOpKind.MAX_OPS_PER_BATCH).isEqualTo(200);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6603")
    @Test
    @DisplayName("MCW-045: param attachment_id sends local files through ledger-cli attachments-upload and never through artifact_chunk; both languages")
    void attachmentIdSaysHowToUploadLocalFiles() {
        assertThat(en("param.attachment_id")).contains("ledger-cli attachments-upload plan", "artifact_begin",
                "attachments-upload send", "--url", "artifact_finish", "never send file bytes through artifact_chunk",
                "session that writes this record");
        assertThat(ko("param.attachment_id")).contains("ledger-cli attachments-upload plan", "artifact_begin",
                "attachments-upload send", "--url", "artifact_finish", "artifact_chunk로 보내지 않는다");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6604")
    @Test
    @DisplayName("MCW-045: param transition_to lists the states that ledger_transition accepts for each entity (the ones that are no verification state, and no UNKNOWN for a task)")
    void transitionTargetsMatchTheStates() {
        Map<String, Set<String>> expected = new LinkedHashMap<>();
        expected.put("issue", names(IssueStatus.values(), null));
        expected.put("spec", names(SpecStatus.values(), null));
        expected.put("task", names(TaskState.values(), TaskState.UNKNOWN));
        expected.put("criterion", names(CriterionState.values(), null));
        Map<String, String> korean = Map.of("issue", "이슈", "spec", "명세", "task", "작업", "criterion", "출시 기준");
        for (Map.Entry<String, Set<String>> entity : expected.entrySet()) {
            assertThat(listed(en("param.transition_to"), entity.getKey())).as("EN " + entity.getKey())
                    .isEqualTo(entity.getValue());
            assertThat(listed(ko("param.transition_to"), korean.get(entity.getKey()))).as("KO " + entity.getKey())
                    .isEqualTo(entity.getValue());
        }
        assertThat(en("param.transition_to")).contains("VERIFIED, MET and NOT_MET", "ledger_review");
    }

    private static Set<String> names(LifecycleState[] states, @Nullable LifecycleState skipped) {
        return Arrays.stream(states).filter(state -> !state.verification() && state != skipped)
                .map(LifecycleState::name).collect(Collectors.toCollection(TreeSet::new));
    }

    /** The upper-case state names after "label:" up to the next full stop. */
    private static Set<String> listed(String text, String label) {
        Matcher matcher = Pattern.compile(Pattern.quote(label) + ": ([A-Z_, ]+)\\.").matcher(text);
        assertThat(matcher.find()).as("%s in %s", label, text).isTrue();
        return Arrays.stream(matcher.group(1).split(",")).map(String::trim).collect(Collectors.toCollection(TreeSet::new));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6605")
    @Test
    @DisplayName("MCW-045: whoami says what can_verify_login means; ledger_review keeps project verify and names the field that a criterion lacks (resolved_by and completed_by exist on issue, spec and task only)")
    void whoamiAndReviewTexts() {
        assertThat(en("tool.ledger_whoami")).contains("any project", "<vendor>:<session-id>", "can_verify_login",
                "single MCP connection");
        assertThat(ko("tool.ledger_whoami")).contains("어느 프로젝트든", "can_verify_login");
        assertThat(en("tool.ledger_review")).contains("project verify", "single MCP connection",
                "a criterion has no such field", "ledger_history");
        assertThat(ko("tool.ledger_review")).contains("ledger_history", "출시 기준에는 해당 필드가 없");
        assertThat(jsonNames(ReadOutputs.Issue.class)).contains("resolved_by");
        assertThat(jsonNames(ReadOutputs.Spec.class)).contains("completed_by");
        assertThat(jsonNames(ReadOutputs.Task.class)).contains("completed_by");
        assertThat(jsonNames(ReadOutputs.Criterion.class)).doesNotContain("resolved_by", "completed_by");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6606")
    @Test
    @DisplayName("MCW-045: both operation keys name OPERATION_CONFLICT; a failed write does not consume the key and keys belong to the session")
    void operationKeysStateTheConflict() {
        for (String key : List.of("param.operation_key", "param.batch_operation_key")) {
            assertThat(en(key)).as(key).contains("OPERATION_CONFLICT");
            assertThat(ko(key)).as(key).contains("OPERATION_CONFLICT");
        }
        assertThat(en("param.operation_key")).contains("does not consume the key", "scoped to the writing session");
        assertThat(ko("param.operation_key")).contains("키를 소모하지 않는다", "세션별");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6607")
    @Test
    @DisplayName("MCW-045: the ID parameters of the save tools state the rules of an ID given on create (project code, canonical zero padding, not above the next number)")
    void saveIdsStateTheRulesOfAGivenId() {
        for (String key : List.of("param.issue_save_id", "param.spec_save_id", "param.task_save_id")) {
            assertThat(en(key)).as(key).contains("canonical zero padding", "not above the next one", "ignoring case");
            assertThat(ko(key)).as(key).contains("표준 0 채움", "다음에 줄 번호", "대소문자");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6608")
    @Test
    @DisplayName("MCW-045: correct names deliverable_update for deliverables; history_id says where the ID comes from; evidence_sha256 needs attachment_id; merged_into names the target rule; times need Z or an offset")
    void smallerWriteTexts() {
        assertThat(en("tool.ledger_correct")).contains("deliverable_update", "issue_update", "merge target");
        assertThat(ko("tool.ledger_correct")).contains("deliverable_update", "병합 대상");
        assertThat(en("param.history_id")).contains("ledger_history", "history_id");
        assertThat(ko("param.history_id")).contains("ledger_history", "history_id");
        assertThat(en("param.evidence_sha256")).contains("attachment_id");
        assertThat(ko("param.evidence_sha256")).contains("attachment_id");
        assertThat(en("param.merged_into")).contains("neither MERGED nor VERIFIED");
        assertThat(ko("param.merged_into")).contains("MERGED", "VERIFIED");
        for (String key : List.of("param.checked_at", "param.observed_at")) {
            assertThat(en(key)).as(key).contains("Z or an offset");
            assertThat(ko(key)).as(key).contains("오프셋");
        }
    }

    // ------------------------------------------------------------------ read tools

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6609")
    @Test
    @DisplayName("MCR-014: keywords are required unless project and milestone are given; milestone needs project and answers an unregistered name with NOT_FOUND; milestone_id is described beside it")
    void searchRulesAreDescribed() {
        assertThat(en("param.keywords")).contains("Required unless both project and milestone are given",
                "case-insensitively", "substrings");
        assertThat(ko("param.keywords")).contains("project", "milestone", "대소문자");
        assertThat(en("param.milestone")).contains("ledger_search", "need project", "NOT_FOUND");
        assertThat(ko("param.milestone")).contains("ledger_search", "NOT_FOUND");
        assertThat(en("param.milestone_filter_id")).contains("milestone_id", "same milestone", "NOT_FOUND");
        assertThat(ko("param.milestone_filter_id")).contains("milestone_id", "같은 마일스톤", "NOT_FOUND");
        assertThat(en("tool.ledger_search")).contains("milestone needs project", "Omit project", "newest first",
                "archived milestones", "no creation time");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6610")
    @Test
    @DisplayName("MCR-014: the attention kinds of param attention_kind are all AttentionKind values, the kinds of the list tools each under the record type that owns it")
    void attentionKindsAreListedByRecordType() {
        Set<String> all = Arrays.stream(AttentionKind.values()).map(Enum::name).collect(Collectors.toCollection(TreeSet::new));
        assertThat(matches("[A-Z][A-Z_]{5,}", en("param.attention_kind"))).isEqualTo(all);
        assertThat(matches("[A-Z][A-Z_]{5,}", ko("param.attention_kind"))).isEqualTo(all);
        String english = en("param.attention_kind");
        Map<HistoryEntity, String> labels = Map.of(HistoryEntity.ISSUE, "Issues accept", HistoryEntity.SPEC,
                "specs accept", HistoryEntity.TASK, "tasks accept");
        for (HistoryEntity entity : labels.keySet()) {
            int start = english.indexOf(labels.get(entity));
            assertThat(start).as(labels.get(entity)).isNotNegative();
            String segment = english.substring(start).split("[;.]", 2)[0];
            assertThat(matches("[A-Z][A-Z_]{5,}", segment)).as(entity.name())
                    .isEqualTo(AttentionKind.of(entity).stream().map(Enum::name).collect(Collectors.toCollection(TreeSet::new)));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6611")
    @Test
    @DisplayName("param attention_kind names exactly the list tools that take it and sends the criterion kinds to ledger_attention, since ledger_criteria has no attention argument")
    void attentionKindNamesOnlyTheToolsThatTakeIt() {
        Set<String> taking = toolMethods().entrySet().stream()
                .filter(tool -> Arrays.stream(tool.getValue().getParameters())
                        .map(parameter -> parameter.getAnnotation(McpToolParam.class))
                        .anyMatch(param -> param != null && "param.attention_kind".equals(param.description())))
                .map(Map.Entry::getKey).collect(Collectors.toCollection(TreeSet::new));
        assertThat(taking).containsExactly("ledger_issues", "ledger_specs", "ledger_tasks");
        assertThat(argumentNames("ledger_criteria")).doesNotContain("attention");
        Set<String> criterionKinds = AttentionKind.of(HistoryEntity.CRITERION).stream().map(Enum::name)
                .collect(Collectors.toCollection(TreeSet::new));
        assertThat(criterionKinds).isNotEmpty();

        for (String text : List.of(en("param.attention_kind"), ko("param.attention_kind"))) {
            assertThat(text).contains(taking.toArray(new String[0])).contains("ledger_criteria", "ledger_attention")
                    .doesNotContain("criteria accept", "기준:");
            int pointer = text.indexOf("ledger_attention");
            for (String kind : criterionKinds) {
                assertThat(text.indexOf(kind)).as("%s is named only where the text sends it to ledger_attention", kind)
                        .isGreaterThan(pointer);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6612")
    @Test
    @DisplayName("MCR-014: the filters that a list tool names in 'Filter by' are arguments of that tool (status, parent_id, milestone, not state, parent)")
    void listToolsNameTheirRealArguments() {
        for (String tool : List.of("ledger_issues", "ledger_specs", "ledger_tasks", "ledger_criteria")) {
            String english = en("tool." + tool);
            Matcher filter = Pattern.compile("Filter by ([a-z_, ]+?)( or ([a-z_]+))?\\.").matcher(english);
            assertThat(filter.find()).as(tool).isTrue();
            Set<String> named = Arrays.stream((filter.group(1) + ", " + filter.group(3)).split(", "))
                    .map(String::trim).filter(name -> !"null".equals(name)).collect(Collectors.toCollection(LinkedHashSet::new));
            assertThat(named).as(tool).isNotEmpty();
            assertThat(argumentNames(tool)).as(tool).containsAll(named);
            assertThat(ko("tool." + tool)).as(tool).contains(named.toArray(new String[0]));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6613")
    @Test
    @DisplayName("MCR-014: the numbers of the detail tools are the code constants: 10 IDs of include_details, the last 5 changes")
    void detailToolsQuoteTheirLimits() {
        int detailIds = GetWithDetailsService.MAX_DETAIL_IDS;
        assertThat(detailIds).isEqualTo(10);
        assertThat(DetailService.RECENT_CHANGES).isEqualTo(5);
        for (String tool : List.of("tool.ledger_issue", "tool.ledger_spec", "tool.ledger_task", "tool.ledger_criterion")) {
            assertThat(en(tool)).as(tool).contains("up to " + detailIds);
            assertThat(ko(tool)).as(tool).contains("최대 " + detailIds + "개");
        }
        for (String tool : List.of("tool.ledger_issue", "tool.ledger_spec", "tool.ledger_criterion")) {
            assertThat(en(tool)).as(tool).contains("the last " + DetailService.RECENT_CHANGES);
            assertThat(ko(tool)).as(tool).contains("최근 " + DetailService.RECENT_CHANGES + "건");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6614")
    @Test
    @DisplayName("MCR-014: ledger_issue explains end (a or b), merged_symptom cases, the owner and the resolver; ledger_spec and ledger_task explain completed_by")
    void detailTextsExplainTheirFields() {
        assertThat(jsonNames(ReadOutputs.Relation.class)).containsExactlyInAnyOrder("kind", "other", "end");
        assertThat(jsonNames(ReadOutputs.Case.class)).contains("source");
        assertThat(jsonNames(ReadOutputs.Issue.class)).contains("owner_actor_id", "resolved_by", "resolved_at");
        assertThat(en("tool.ledger_issue")).contains("relations lists kind, other and end", "end is a or b",
                "merged_symptom", "owner_actor_id", "resolved_by", "resolved_at");
        assertThat(ko("tool.ledger_issue")).contains("relations", "end", "merged_symptom", "resolved_by");
        for (String tool : List.of("tool.ledger_spec", "tool.ledger_task")) {
            assertThat(en(tool)).as(tool).contains("completed_by is the author of the latest completion report");
            assertThat(ko(tool)).as(tool).contains("completed_by");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6615")
    @Test
    @DisplayName("MCR-014: ledger_history reads oldest first and says why entity_id of a record does not find its cases, deliverables and links")
    void historyTextsStateTheOrderAndTheKeys() {
        assertThat(en("tool.ledger_history")).contains("oldest first", "id_from", "at_from", "entity_id");
        assertThat(ko("tool.ledger_history")).contains("오래된 것부터", "id_from", "at_from", "entity_id");
        assertThat(en("param.entity_id")).contains("<issue ID>|<number>");
        assertThat(ko("param.entity_id")).contains("<issue ID>|<number>");
        assertThat(en("param.history_ids")).contains("empty list means no ID filter");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6616")
    @Test
    @DisplayName("MCR-014: ledger_projects matches a display_name as a case-insensitive substring; ledger_criteria, ledger_search and ledger_stats leave out archived milestones; ledger_attention covers all four entity kinds")
    void listAndStatsTexts() {
        assertThat(en("tool.ledger_projects")).contains("case-insensitive substring of display_name", "list all readable projects",
                "open/total item counts");
        assertThat(ko("tool.ledger_projects")).contains("포함된 문구", "읽기 허용된 프로젝트를 모두 나열", "미완료·전체 항목 건수");
        assertThat(en("tool.ledger_criteria")).contains("archived milestones");
        assertThat(en("tool.ledger_stats")).contains("archived milestones", "by state", "by severity", "per-UTC-day",
                "open/total item counts");
        assertThat(ko("tool.ledger_stats")).contains("보관 처리한 마일스톤", "심각도별", "미완료·전체 항목 건수");
        for (Class<?> readinessRecord : List.of(ReadOutputs.ReadinessSummary.class, ReadOutputs.MilestoneSummary.class)) {
            assertThat(jsonNames(readinessRecord)).contains("open_issues", "total_issues", "open_specs", "total_specs",
                    "open_tasks", "total_tasks");
        }
        assertThat(en("param.include_milestones")).contains("open_issues", "total_issues", "open_specs", "total_specs",
                "open_tasks", "total_tasks");
        assertThat(ko("param.include_milestones")).contains("open_issues", "total_issues", "open_specs", "total_specs",
                "open_tasks", "total_tasks");
        assertThat(jsonNames(ReadOutputs.DayCount.class)).doesNotContain("criteria");
        assertThat(en("tool.ledger_attention")).contains("issues, specs, tasks and criteria", "milestone");
        assertThat(Arrays.stream(AttentionKind.values()).map(AttentionKind::entity).collect(Collectors.toSet()))
                .containsExactlyInAnyOrder(HistoryEntity.ISSUE, HistoryEntity.SPEC, HistoryEntity.TASK,
                        HistoryEntity.CRITERION);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6617")
    @Test
    @DisplayName("MCR-014: ledger_codes names the fields of a code row (the JSON names of CodeRow); the filters name the limits of the code: 32 characters of a priority, the Z of a time")
    void codeAndFilterTexts() {
        Set<String> fields = matches("[a-z]+_[a-z]+", en("tool.ledger_codes").replace("include_inactive", ""));
        assertThat(fields).isEqualTo(Set.of("name_ko", "name_en", "description_ko", "description_en", "attribute_labels"));
        assertThat(jsonNames(ReadOutputs.CodeRow.class)).containsAll(fields).contains("direction", "attributes");
        assertThat(en("tool.ledger_codes")).contains("direction");
        assertThat(en("param.priority_filter")).contains(Integer.toString(TextRule.PRIORITY.max()));
        assertThat(ko("param.priority_filter")).contains(Integer.toString(TextRule.PRIORITY.max()));
        for (String key : List.of("param.at_from", "param.at_to", "param.created_from", "param.created_to")) {
            assertThat(en(key)).as(key).contains("Z or an offset");
            assertThat(ko(key)).as(key).contains("오프셋");
        }
        assertThat(en("param.exclude_status")).contains("Upper-case");
        assertThat(en("param.severity")).contains("ledger_codes");
        assertThat(en("param.category")).contains("ledger_codes");
        assertThat(en("param.owner")).doesNotContainIgnoringCase("role").contains("owner_actor_id");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6618")
    @Test
    @DisplayName("MCR-014: param project is required for the four list tools, the decision record list, the test case read and the work rules read only, "
            + "and the text of the shared parameter says exactly that for the four (the other three have texts of their own)")
    void projectIsRequiredForTheListToolsOnly() {
        Set<String> required = new TreeSet<>();
        toolMethods().forEach((tool, method) -> {
            for (Parameter parameter : method.getParameters()) {
                McpToolParam annotation = parameter.getAnnotation(McpToolParam.class);
                if (annotation != null && "project".equals(parameter.getName()) && annotation.required()) {
                    required.add(tool);
                }
            }
        });
        assertThat(required).containsExactlyInAnyOrder("ledger_issues", "ledger_specs", "ledger_tasks", "ledger_criteria",
                "ledger_adrs", "ledger_tests", "ledger_rules");
        required.remove("ledger_adrs");
        required.remove("ledger_tests");
        required.remove("ledger_rules");
        for (String tool : required) {
            assertThat(en("param.project")).contains(tool);
            assertThat(ko("param.project")).contains(tool);
        }
    }

    // ------------------------------------------------------------------ attachment tools and the server instructions

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6619")
    @Test
    @DisplayName("ATA-048: the server instructions name ledger-cli, --url and attachment_id, and refer only to tools that exist")
    void instructionsTellTheCliPathAndTheServerAddress() {
        String instructions = instructions();

        assertThat(instructions).contains("ledger-cli attachments-upload plan", "ledger-cli attachments-upload send",
                "--url=<server address>", "ledger-cli attachments-download", "attachment_id", "attachmentId",
                "fields argument", "save, transition, record, link and correct tools", "ledger_batch", "ledger_review");
        assertThat(TOOL_NAME.matcher(instructions).results().map(MatchResult::group).distinct().toList())
                .isSubsetOf(ToolNames.all());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6620")
    @Test
    @DisplayName("VER-43: the tool map of the server instructions names every tool of the server, so a tool added by a later "
            + "feature is not left out of the map")
    void instructionsNameEveryTool() {
        List<String> named = TOOL_NAME.matcher(instructions()).results().map(MatchResult::group).distinct().toList();

        assertThat(named).containsAll(ToolNames.all());
    }

    private static String instructions() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        return Objects.requireNonNull(yaml.getObject(), "application.yml").getProperty("spring.ai.mcp.server.instructions");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6621")
    @Test
    @DisplayName("ATA-048: artifact_begin and artifact_read give the arguments of the CLI commands and the --url rule, in English and Korean")
    void beginAndReadNameTheCliArguments() {
        for (ResourceBundle bundle : List.of(EN, KO)) {
            assertThat(bundle.getString("tool.artifact_begin")).contains("--file-list", "--operation-key", "--staging",
                    "--url", "attachments-upload send", "fields");
            assertThat(bundle.getString("tool.artifact_read")).contains("--plan", "--out", "--url", "attachments-download");
        }
        assertThat(en("tool.artifact_read")).contains("the output file must not exist");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6622")
    @Test
    @DisplayName("ATA-048: artifact_finish names ARTIFACT_BUSY, ARTIFACT_EXPIRED, a new operationKey after a hash mismatch; the 10 minutes are the default upload TTL")
    void finishNamesTheRecoveries() {
        assertThat(en("tool.artifact_finish")).contains("ARTIFACT_BUSY", "ARTIFACT_EXPIRED", "new operationKey",
                "10 minutes", "bytes are kept until expiry");
        assertThat(ko("tool.artifact_finish")).contains("ARTIFACT_BUSY", "ARTIFACT_EXPIRED", "새 operationKey", "10분");
        assertThat(uploadTtlMinutes()).isEqualTo(10);
        assertThat(en("tool.artifact_begin")).contains("10 minutes", "70 minutes", "fresh tickets");
    }

    private static long uploadTtlMinutes() {
        Map<String, String> source = Map.of("ledger.attachments.directory", Path.of("data", "files").toAbsolutePath().toString(),
                "ledger.attachments.key-directory", Path.of("keys").toAbsolutePath().toString());
        // a converter of this Binder alone (an editor initializer makes one): the shared one of Boot fills its editors
        // lazily without a lock, test classes run concurrently, and a lost race leaves "no converter" (for example
        // String -> Path) cached for the whole JVM
        AttachmentProperties properties = new Binder(List.of(new MapConfigurationPropertySource(source)), null,
                null, _ -> { }).bind("ledger.attachments", AttachmentProperties.class).get();
        return properties.uploadTtl().toMinutes();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6623")
    @Test
    @DisplayName("ATA-048: artifact_chunk takes 1..262144 bytes and none for an empty file; artifact_data quotes the chunk size and the base64 length of the code")
    void chunkTextsQuoteTheCodeLimits() {
        int chunk = AttachmentProperties.CHUNK_BYTES;
        int base64 = (chunk + 2) / 3 * 4;
        assertThat(en("tool.artifact_chunk")).contains("1.." + chunk, "0 bytes needs no chunk");
        assertThat(ko("tool.artifact_chunk")).contains("1.." + chunk, "0바이트 파일");
        for (ResourceBundle bundle : List.of(EN, KO)) {
            assertThat(bundle.getString("param.artifact_data")).contains("1.." + chunk, Integer.toString(base64),
                    "ledger-cli attachments-upload send");
            assertThat(bundle.getString("param.artifact_max_bytes")).contains(Integer.toString(chunk));
            assertThat(bundle.getString("tool.artifact_download_chunk")).contains(Integer.toString(chunk));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6624")
    @Test
    @DisplayName("ATA-048: artifact_status separates received from the next chunk number; artifact_download_chunk names the fields of its page; artifact_attachment_id names the ledger as a source")
    void statusDownloadAndIdTexts() {
        assertThat(en("tool.artifact_status")).contains("next chunk number to send", "attachments-upload send");
        assertThat(ko("tool.artifact_status")).contains("다음에 보낼 청크 번호");
        Set<String> pageFields = jsonNames(AttachmentOutputs.DownloadChunk.class);
        assertThat(pageFields).contains("offsetBytes", "totalBytes", "size", "data");
        for (ResourceBundle bundle : List.of(EN, KO)) {
            assertThat(bundle.getString("tool.artifact_download_chunk")).contains("offsetBytes", "totalBytes", "size");
            assertThat(bundle.getString("param.artifact_attachment_id")).contains("attachment_id", "artifact_finish");
        }
        assertThat(jsonNames(ReadOutputs.Deliverable.class)).contains("attachment_id");
        assertThat(jsonNames(ReadOutputs.Case.class)).contains("attachment_id");
        assertThat(jsonNames(ReadOutputs.History.class)).contains("attachment_id");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6625")
    @Test
    @DisplayName("ATA-048: artifact_operation_key states what a repeated key does while the upload is open and after artifact_finish; host_attestation states that artifact_download_chunk takes none")
    void keyAndAttestationTexts() {
        for (ResourceBundle bundle : List.of(EN, KO)) {
            assertThat(bundle.getString("param.artifact_operation_key")).contains("ARTIFACT_OPERATION_CONFLICT",
                    "artifact_finish");
            assertThat(bundle.getString("param.host_attestation")).contains("artifact_download_chunk", "downloadTicket");
        }
        assertThat(ToolContract.DOWNLOAD).containsExactly("artifact_download_chunk");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6626")
    @Test
    @DisplayName("ATA-048: param result_fields states the limits of ResultOptions (16 paths of up to 4 names) and the fields that always stay, and that structured_only turns the text into OK")
    void resultOptionTexts() throws ReflectiveOperationException {
        Class<?> options = Class.forName("org.veridger.mcp.catalog.ResultOptions");
        var maxFields = options.getDeclaredField("MAX_FIELDS");
        maxFields.setAccessible(true);
        assertThat(en("param.result_fields")).contains("1.." + maxFields.getInt(null), "up to 4 names");
        assertThat(ko("param.result_fields")).contains("1.." + maxFields.getInt(null), "4단계");
        for (ResourceBundle bundle : List.of(EN, KO)) {
            assertThat(bundle.getString("param.result_fields"))
                    .contains("truncated", "next_cursor", "at_from", "at_to", "not_found", "chain_truncated");
        }
        assertThat(en("param.structured_only")).contains("just OK", "only when the client reads structuredContent");
        assertThat(ko("param.structured_only")).contains("OK", "structuredContent");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6627")
    @Test
    @DisplayName("ATA-048: with no active category the text tells the caller to ask the server owner, who runs ledger-cli code-set")
    void emptyCatalogTextSendsTheCallerToTheOwner() {
        for (ResourceBundle bundle : List.of(EN, KO)) {
            assertThat(bundle.getString("catalog.empty")).contains("ledger-cli code-set {0}", "<code> <name-ko>");
        }
        assertThat(en("catalog.empty")).contains("server owner");
        assertThat(ko("catalog.empty")).contains("서버 소유자");
    }

    // ------------------------------------------------------------------ the bundles as a whole

    private static final Map<String, TextRule> FIELD_RULES = Map.ofEntries(Map.entry("field.title", TextRule.TITLE),
            Map.entry("field.symptom", TextRule.SYMPTOM), Map.entry("field.root_cause", TextRule.ROOT_CAUSE),
            Map.entry("field.summary", TextRule.SUMMARY),
            Map.entry("field.acceptance_criteria", TextRule.ACCEPTANCE_CRITERIA),
            Map.entry("field.priority", TextRule.PRIORITY), Map.entry("field.purpose", TextRule.PURPOSE),
            Map.entry("field.success_condition", TextRule.SUCCESS_CONDITION),
            Map.entry("field.origin_ref", TextRule.ORIGIN_REF), Map.entry("field.origin_quote", TextRule.ORIGIN_QUOTE),
            Map.entry("field.milestone", TextRule.MILESTONE_NAME),
            Map.entry("field.goal_label", TextRule.GOAL_LABEL), Map.entry("field.code", TextRule.CRITERION_CODE),
            Map.entry("field.criterion_text", TextRule.CRITERION_TEXT));

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6628")
    @Test
    @DisplayName("MCC-029: the number of characters that a field description names is the limit of TextRule, in English and Korean")
    void fieldLimitsAreTheLimitsOfTheCode() {
        Pattern limit = Pattern.compile("(?:up to |1\\.\\.|최대 )(\\d+)");
        for (Map.Entry<String, TextRule> rule : FIELD_RULES.entrySet()) {
            for (ResourceBundle bundle : List.of(EN, KO)) {
                Matcher matcher = limit.matcher(bundle.getString(rule.getKey()));
                assertThat(matcher.find()).as(rule.getKey()).isTrue();
                assertThat(Integer.parseInt(matcher.group(1))).as(rule.getKey()).isEqualTo(rule.getValue().max());
            }
        }
        assertThat(FIELD_RULES.keySet()).containsAll(
                Stream.of(EN.keySet(), KO.keySet()).flatMap(Set::stream).filter(key -> key.startsWith("field."))
                        .filter(key -> en(key).contains("characters")).toList());

        // v17 test case parameter limits match domain/application constants in both EN and KO bundles
        for (ResourceBundle bundle : List.of(EN, KO)) {
            assertThat(bundle.getString("param.tc_title"))
                    .contains(Integer.toString(org.veridger.domain.value.TestCaseText.MAX_TITLE));
            assertThat(bundle.getString("param.tc_purpose"))
                    .contains(Integer.toString(org.veridger.domain.value.TestCaseText.MAX_PURPOSE));
            assertThat(bundle.getString("param.tc_preconditions"))
                    .contains(Integer.toString(org.veridger.domain.value.TestCaseText.MAX_PRECONDITIONS));
            assertThat(bundle.getString("param.tc_steps"))
                    .contains(Integer.toString(org.veridger.domain.value.TestCaseText.MAX_STEPS));
            assertThat(bundle.getString("param.tc_expected_result"))
                    .contains(Integer.toString(org.veridger.domain.value.TestCaseText.MAX_EXPECTED_RESULT));
            assertThat(bundle.getString("param.tc_inputs"))
                    .contains(Integer.toString(org.veridger.domain.value.TestCaseText.MAX_INPUTS));
            assertThat(bundle.getString("param.tc_postconditions"))
                    .contains(Integer.toString(org.veridger.domain.value.TestCaseText.MAX_POSTCONDITIONS));
            assertThat(bundle.getString("param.tc_environment"))
                    .contains(Integer.toString(org.veridger.domain.value.TestCaseText.MAX_ENVIRONMENT));
            assertThat(bundle.getString("param.sync_tests"))
                    .contains(Integer.toString(org.veridger.testformat.TestNames.MAX_BYTES), "UTF-8");
            assertThat(bundle.getString("param.tc_milestone_ids"))
                    .contains(Integer.toString(org.veridger.application.write.TestCaseSaveCommand.MAX_MILESTONES));
            assertThat(bundle.getString("param.sync_milestone_ids"))
                    .contains(Integer.toString(org.veridger.application.write.TestCaseSaveCommand.MAX_MILESTONES));
            assertThat(bundle.getString("param.tc_priority_filter")).doesNotContain("\"\"");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6876")
    @Test
    @DisplayName("MCC-029: the limits that the test case texts quote are the constants of the code in both languages: "
            + "framework, path, the number of tests, of their case numbers and of the parts of a result, the name of a "
            + "suite, the milestones of a sync, and the view chosen without one")
    void testCaseLimitsAreTheConstantsOfTheCode() {
        int framework = org.veridger.domain.value.TestCaseText.MAX_FRAMEWORK;
        int path = org.veridger.domain.value.TestCaseText.MAX_PATH;
        int tests = org.veridger.application.write.TestSyncOperation.MAX_TESTS;
        int caseIds = org.veridger.testformat.TestNdjsonReader.MAX_CASE_IDS;
        int parts = org.veridger.domain.rule.TestCaseResult.MAX_PARTS;
        int partMessage = org.veridger.testformat.ResultMessage.MAX_PART_CHARS;
        int suite = org.veridger.testformat.TestNames.MAX_LABEL;
        int milestones = org.veridger.application.write.TestCaseSaveCommand.MAX_MILESTONES;

        assertThat(en("param.sync_tests")).contains("1.." + tests, "checks, 0.." + caseIds,
                "framework (<=" + framework + " chars)", "path (its source file, <=" + path + " chars)");
        assertThat(ko("param.sync_tests")).contains("1.." + tests + "개", "번호 0.." + caseIds + "개",
                "framework(" + framework + "자 이하)", "path(소스 파일, " + path + "자 이하)");
        assertThat(en("param.test_results")).contains("parts (0.." + parts + ")", "first " + partMessage + " chars");
        assertThat(ko("param.test_results")).contains("parts(0.." + parts + "개)", "앞 " + partMessage + "자");
        assertThat(en("param.sync_suite")).contains("1.." + suite + " letters");
        assertThat(ko("param.sync_suite")).contains("1.." + suite + "자");
        for (String key : List.of("param.tc_milestones", "param.sync_milestone_id", "param.sync_milestone",
                "param.sync_milestones")) {
            assertThat(en(key)).as(key).contains("0.." + milestones);
            assertThat(ko(key)).as(key).contains("0.." + milestones);
        }
        // the four milestone arguments of a sync add up: each one names the union, none wins over another
        for (String key : List.of("param.sync_milestone_id", "param.sync_milestone")) {
            assertThat(en(key)).as(key).contains("union").doesNotContain("wins over", "when milestone_id is omitted");
            assertThat(ko(key)).as(key).contains("합집합");
        }

        // every view is listed, and the view without one is the one that TestReadService picks (TCM-MCP-08 runs it)
        List<String> views = Arrays.stream(org.veridger.domain.rule.TestView.values())
                .map(org.veridger.domain.rule.TestView::token).toList();
        assertThat(matches("\\b(" + String.join("|", views) + ")\\b", en("param.test_view").split("\\. Default")[0]))
                .containsExactlyInAnyOrderElementsOf(views);
        assertThat(en("param.test_view")).contains("without id: catalog", "run for a run ID (<PROJECT_CODE>-TR-NNNN)",
                "case for any other id");
        assertThat(ko("param.test_view")).contains("id가 없으면 기본값은 catalog", "실행 ID(<PROJECT_CODE>-TR-NNNN)는 run",
                "그 밖의 id는 case");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6877")
    @Test
    @DisplayName("MCC-029: the kind of ledger_link names every structural link kind with the scope its check asks for, in both languages")
    void linkKindNamesEveryStructuralKindAndItsScope() {
        List<String> structural = Arrays.stream(org.veridger.domain.rule.LinkKind.values())
                .filter(kind -> kind != org.veridger.domain.rule.LinkKind.RELATION)
                .map(org.veridger.domain.rule.LinkKind::token).toList();
        for (ResourceBundle bundle : List.of(EN, KO)) {
            String kind = bundle.getString("param.kind").replace(" (", "(");
            for (String token : structural) {
                boolean named = kind.contains(token) || token.startsWith("criterion_") && kind.contains("criterion_*");
                assertThat(named).as("%s names %s", bundle.getLocale(), token).isTrue();
            }
            assertThat(kind).contains(org.veridger.domain.rule.Scope.ISSUE_UPDATE.token() + "(issue_task",
                    org.veridger.domain.rule.Scope.SPEC_UPDATE.token() + "(issue_spec/spec_task)",
                    org.veridger.domain.rule.Scope.ISSUE_UPDATE.token() + "(issue_rule,",
                    org.veridger.domain.rule.Scope.TEST_SYNC.token() + "(test_case_milestone,",
                    org.veridger.domain.rule.Scope.SPEC_UPDATE.token() + "(test_case_spec,");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6629")
    @Test
    @DisplayName("MCC-029: the limit of a field that has a bounded column is the width of the column (title, priority, origin_quote, milestone_name, goal_label, criterion code)")
    void fieldLimitsAreTheWidthOfTheColumns() throws IOException {
        String schema = resource("/db/V1__core_tables.sql");
        assertThat(width(schema, "issue", "title")).isEqualTo(TextRule.TITLE.max());
        assertThat(width(schema, "spec", "title")).isEqualTo(TextRule.TITLE.max());
        assertThat(width(schema, "task", "title")).isEqualTo(TextRule.TITLE.max());
        assertThat(width(schema, "spec", "priority")).isEqualTo(TextRule.PRIORITY.max());
        assertThat(width(schema, "spec", "origin_quote")).isEqualTo(TextRule.ORIGIN_QUOTE.max());
        assertThat(width(schema, "task", "origin_quote")).isEqualTo(TextRule.ORIGIN_QUOTE.max());
        assertThat(width(schema, "milestone_criterion", "milestone_name")).isEqualTo(TextRule.MILESTONE_NAME.max());
        assertThat(width(schema, "milestone_criterion", "goal_label")).isEqualTo(TextRule.GOAL_LABEL.max());
        assertThat(width(schema, "milestone_criterion", "code")).isEqualTo(TextRule.CRITERION_CODE.max());
    }

    private static int width(String schema, String table, String column) {
        Matcher block = Pattern.compile("CREATE TABLE " + table + " \\((.*?)\\n\\);", Pattern.DOTALL).matcher(schema);
        assertThat(block.find()).as(table).isTrue();
        Matcher found = Pattern.compile("\\n\\s+" + column + " VARCHAR\\((\\d+)\\)").matcher(block.group(1));
        assertThat(found.find()).as(table + "." + column).isTrue();
        return Integer.parseInt(found.group(1));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6630")
    @Test
    @DisplayName("MCC-029: the header counts of the bundles are the tools of the server: 50 in all, 23 write, 6 attachment, 21 read tools, and each section holds exactly those tools")
    void headerAndSectionCountsAreTheToolCounts() throws IOException {
        List<String> lines = Arrays.asList(resource("/messages/mcp.properties").split("\\R"));
        Matcher header = Pattern.compile("descriptions of all (\\d+) tools").matcher(lines.getFirst());
        assertThat(header.find()).isTrue();
        assertThat(Integer.parseInt(header.group(1))).isEqualTo(ToolNames.all().size()).isEqualTo(50);

        Map<String, List<String>> sections = Map.of("write tools", ToolNames.WRITE, "attachment tools",
                Stream.concat(ToolNames.ATTACHMENT.stream(), ToolContract.DOWNLOAD.stream()).toList(), "read tools",
                ToolNames.READ);
        Map<String, List<String>> koreanSections = Map.of("쓰기 도구", ToolNames.WRITE, "첨부 도구",
                Stream.concat(ToolNames.ATTACHMENT.stream(), ToolContract.DOWNLOAD.stream()).toList(), "읽기 도구",
                ToolNames.READ);
        assertThat(sectionTools("/messages/mcp.properties", "---- ([a-z ]+tools) \\((\\d+)\\)")).hasSameSizeAs(sections)
                .allSatisfy((name, found) -> assertThat(found).as(name).containsExactlyInAnyOrderElementsOf(sections.get(name)));
        assertThat(sectionTools("/messages/mcp_ko.properties", "---- ([가-힣 ]+ 도구) \\((\\d+)\\)"))
                .hasSameSizeAs(koreanSections).allSatisfy((name, found) -> assertThat(found).as(name)
                        .containsExactlyInAnyOrderElementsOf(koreanSections.get(name)));
    }

    /** The tool keys under each heading "---- name (count)", checked against the count of the heading. */
    private static Map<String, List<String>> sectionTools(String path, String heading) throws IOException {
        String text = resource(path);
        Map<String, List<String>> sections = new LinkedHashMap<>();
        Pattern title = Pattern.compile(heading);
        List<String> current = null;
        for (String line : text.split("\\R")) {
            Matcher matcher = title.matcher(line);
            if (matcher.find()) {
                current = new ArrayList<>();
                sections.put(matcher.group(1).trim(), current);
                assertThat(Integer.parseInt(matcher.group(2))).as(line).isPositive();
            } else if (line.startsWith("# ----")) {
                current = null;
            } else if (current != null && line.startsWith("tool.")) {
                current.add(line.substring("tool.".length(), line.indexOf('=')));
            }
        }
        for (Map.Entry<String, List<String>> section : sections.entrySet()) {
            Matcher count = Pattern.compile("---- " + Pattern.quote(section.getKey()) + " \\((\\d+)\\)").matcher(text);
            assertThat(count.find()).as(section.getKey()).isTrue();
            assertThat(section.getValue()).as(section.getKey()).hasSize(Integer.parseInt(count.group(1)));
        }
        return sections;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6631")
    @Test
    @DisplayName("MCC-029: the note that ends the line of a relation kind is a message of the bundle (catalog.directed, catalog.undirected), not an English literal of ToolCatalog")
    void directionNotesAreBundleTexts() {
        for (ResourceBundle bundle : List.of(EN, KO)) {
            assertThat(bundle.containsKey("catalog.directed")).isTrue();
            assertThat(bundle.containsKey("catalog.undirected")).isTrue();
        }
        assertThat(en("catalog.directed")).isEqualTo("[directed: a->b]");
        assertThat(en("catalog.undirected")).isEqualTo("[undirected]");
        assertThat(Arrays.stream(ToolCatalog.class.getDeclaredFields()).filter(field -> field.getType() == String.class)
                .map(Field::getName).toList()).noneMatch(name -> name.endsWith("_NOTE"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6632")
    @Test
    @DisplayName("MCC-029: English and Korean keys say the same: every key has both texts, and a key has the same numbers of two digits or more, the same upper-case codes and the same tool names in both")
    void bothLanguagesNameTheSameThings() {
        assertThat(texts(EN)).isEqualTo(texts(KO));
        List<String> differences = new ArrayList<>();
        for (String key : texts(EN)) {
            if (key.startsWith("catalog.")) {
                continue;
            }
            for (String regex : List.of("(?<!\\d)\\d{2,}(?![\\d진])", "\\b[A-Z][A-Z_]{3,}\\b", "\\b(?:ledger|artifact)_[a-z][a-z0-9_]*")) {
                Set<String> english = matches(regex, en(key));
                Set<String> korean = matches(regex, ko(key));
                if (!english.equals(korean)) {
                    Set<String> onlyEnglish = new TreeSet<>(english);
                    onlyEnglish.removeAll(korean);
                    Set<String> onlyKorean = new TreeSet<>(korean);
                    onlyKorean.removeAll(english);
                    differences.add(key + " " + regex + " only EN " + onlyEnglish + " only KO " + onlyKorean);
                }
            }
        }
        assertThat(differences).isEmpty();
    }

    /** The keys of the bundle: every one of them is a text. */
    private static Set<String> texts(ResourceBundle bundle) {
        return new TreeSet<>(bundle.keySet());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6633")
    @Test
    @DisplayName("MCC-029: the descriptions use none of the words of earlier editions (REPORTED_DONE, report done, defect, reopen, and role except for the argument of that name)")
    void noWordOfAnEarlierEditionIsLeft() {
        Set<String> aboutTheArgument = textsOfToolsThatTake("role");
        assertThat(aboutTheArgument).contains("tool.ledger_rules", "tool.ledger_rule_propose", "param.rules_format");
        for (String key : texts(EN)) {
            assertThat(en(key)).as(key).doesNotContainIgnoringCase("REPORTED_DONE").doesNotContainIgnoringCase("report done")
                    .doesNotContainIgnoringCase("defect").doesNotContainIgnoringCase("reopen");
            if (!aboutTheArgument.contains(key)) {
                assertThat(en(key)).as(key).doesNotContainPattern("\\brole\\b");
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7971")
    @Test
    @DisplayName("the texts of the work rules call the argument role by its name in both languages")
    void theArgumentRoleIsCalledByItsName() {
        for (ResourceBundle bundle : List.of(EN, KO)) {
            for (String key : List.of("tool.ledger_rules", "tool.ledger_rule_propose", "param.rules_format")) {
                assertThat(bundle.getString(key)).as("%s %s", bundle.getLocale(), key).containsPattern("(?<![a-z_])role(?![a-z_])");
            }
        }
    }

    /** The keys of the texts of the tools with this argument: of each tool and of all its arguments. */
    private static Set<String> textsOfToolsThatTake(String argument) {
        Set<String> keys = new TreeSet<>();
        toolMethods().forEach((tool, method) -> {
            List<Parameter> parameters = List.of(method.getParameters());
            if (parameters.stream().anyMatch(parameter -> argument.equals(parameter.getName()))) {
                keys.add("tool." + tool);
                parameters.stream().map(parameter -> parameter.getAnnotation(McpToolParam.class)).filter(Objects::nonNull)
                        .forEach(described -> keys.add(described.description()));
            }
        });
        return keys;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6878")
    @Test
    @DisplayName("an empty priority is described where it is accepted: it clears the priority on an edit")
    void theEmptyPriorityIsDescribedAndAccepted() {
        assertThat(en("param.tc_priority")).contains("P1, P2, or P3", "\"\" clears on edit");
        assertThat(ko("param.tc_priority")).contains("P1, P2, P3", "고칠 때 \"\"는 비운다");

        List<AnnotatedElement> declared = List.of(
                Arrays.stream(toolMethods().get("ledger_test_case_save").getParameters())
                        .filter(parameter -> "priority".equals(parameter.getName())).findFirst().orElseThrow(),
                Arrays.stream(BatchOp.TestCaseSave.class.getRecordComponents())
                        .filter(component -> "priority".equals(component.getName())).findFirst().orElseThrow());
        for (AnnotatedElement priority : declared) {
            assertThat(priority.getAnnotation(Choice.class).fixed()).as("%s", priority).containsExactly("");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6879")
    @Test
    @DisplayName("both languages say the same about a decision made on create, the milestone of a test scope "
            + "and the IDs a test view takes")
    void bothLanguagesStateTheSameConditions() {
        assertThat(en("tool.ledger_adr_save")).contains("starts PROPOSED unless status is ACCEPTED or REJECTED",
                "need adr_update, also on create");
        assertThat(ko("tool.ledger_adr_save")).contains("status가 ACCEPTED나 REJECTED가 아니면 기록은 PROPOSED로 시작",
                "만들 때도 adr_update가 필요");
        assertThat(en("param.adr_status")).contains("may be created ACCEPTED or REJECTED at once");
        assertThat(ko("param.adr_status")).contains("바로 ACCEPTED 또는 REJECTED로 만들 수 있다");

        assertThat(en("param.ops")).contains("defaults to the one its selectors read, else the item's only one",
                "the item must be in that milestone");
        assertThat(ko("param.ops")).contains("선택자가 읽는 마일스톤이고, 선택자가 없으면 항목의 유일한 마일스톤",
                "항목이 그 마일스톤에 있어야 한다");

        for (ResourceBundle bundle : List.of(EN, KO)) {
            assertThat(bundle.getString("param.test_view_id")).contains("<PROJECT_CODE>-TC-<KIND>-<NNNN>",
                    "<PROJECT_CODE>-TR-NNNN");
        }
        assertThat(en("param.test_view_id")).contains("a pre-17 ID <PROJECT_CODE>-TC-<6+ digits> finds the case that replaced it");
        assertThat(ko("param.test_view_id")).contains("17 이전 ID <PROJECT_CODE>-TC-<6자리 이상 숫자>는 이를 대체한 케이스를 찾는다");
        assertThat(TestCaseId.isPreV17Format("APP-TC-000001")).isTrue();
        assertThat(TestCaseId.isPreV17Format("APP-TC-00001")).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6880")
    @Test
    @DisplayName("every text of the test gate says that a completion needs met cases, and that tests_waived_reason is for work that "
            + "has none; no text offers an agent a reason in place of a verification record or a rule check")
    void theTestGateNeedsAScope() {
        for (String key : List.of("tool.ledger_transition", "tool.ledger_record_deliverable", "param.mark_done")) {
            assertThat(en(key)).as(key).contains("test_gate", "tests_waived_reason", "no test case")
                    .doesNotContain("verification_waived_reason", "rules_waived_reason");
            assertThat(ko(key)).as(key).contains("test_gate", "tests_waived_reason", "케이스가 없는 일")
                    .doesNotContain("verification_waived_reason", "rules_waived_reason");
        }
        assertThat(en("tool.ledger_projects")).contains("test_gate that completing issues and tasks needs a met, non-empty test scope");
        assertThat(ko("tool.ledger_projects")).contains("test_gate는 이슈·작업 완료에 비어 있지 않고 충족된 테스트 범위가 필요한지");
        assertThat(en("param.tests_waived_reason")).contains("only while no case is in the test scope");
        assertThat(ko("param.tests_waived_reason")).contains("테스트 범위에 케이스가 없을 때만");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6881")
    @Test
    @DisplayName("an operation of a batch declares the same closed set or code group for an argument as the tool that does it alone")
    void aBatchOperationHasTheChoicesOfItsTool() {
        Map<String, Method> tools = toolMethods();
        Set<String> compared = new TreeSet<>();
        for (JsonSubTypes.Type op : BatchOp.class.getAnnotation(JsonSubTypes.class).value()) {
            Method tool = tools.get("ledger_" + op.name());
            if (tool == null) {
                continue;
            }
            Map<String, Parameter> parameters = Arrays.stream(tool.getParameters())
                    .collect(Collectors.toMap(Parameter::getName, parameter -> parameter));
            for (RecordComponent component : op.value().getRecordComponents()) {
                String name = component.getAccessor().getAnnotation(JsonProperty.class).value();
                Parameter parameter = parameters.get(name);
                if (parameter != null) {
                    String place = op.name() + "." + name;
                    assertThat(component.getAnnotation(Choice.class)).as(place).isEqualTo(parameter.getAnnotation(Choice.class));
                    assertThat(component.getAnnotation(CommonCode.class)).as(place)
                            .isEqualTo(parameter.getAnnotation(CommonCode.class));
                    compared.add(place);
                }
            }
        }
        assertThat(compared).contains("transition.entity", "transition.to", "record_deliverable.target_entity",
                "record_deliverable.kind", "record_deliverable.check_result", "link.kind", "test_case_save.kind");
    }
}
