// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.workrule.WorkRuleEnforcementPolicy;
import org.veridger.application.write.Rows;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.workrule.RulesEnforce;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CodeCatalog;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.model.ProjectAttrValue;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.LockOrder;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The attributes of projects: their definitions and the values of each project. Only the owner writes them (the admin web and
 * the CLI; no MCP tool does). A change of the values of a project raises its version and is recorded in the audit trail of the
 * owner as {@link OwnerAction#PROJECT_EDITED} with {@code name=value}; a change of a definition is recorded as
 * {@link OwnerAction#PROJECT_ATTR_DEF}. A call that changes nothing writes nothing.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class ProjectAttributeService {

    /**
     * A definition to add (no {@code version}) or to change (the {@code version} that was read). The English name falls back to
     * the Korean one, the type to TEXT, the state to ACTIVE, the maximum to 1 (10 for a multi-valued attribute). A system
     * attribute keeps its type, code group and number of values.
     */
    public record DefinitionCommand(@Nullable String name, @Nullable String nameKo, @Nullable String nameEn,
            @Nullable String type, @Nullable String codeGroup, @Nullable Boolean multi, @Nullable Boolean main,
            @Nullable Boolean required, @Nullable Integer maxCount, @Nullable String defaultValue,
            @Nullable String showWhen, @Nullable Integer sortOrder, @Nullable String state, @Nullable Long version) {
    }

    /** The values that a change would store: the rows by attribute and the {@code name=value} texts for the audit row. */
    public record ValuesPlan(String projectId, Map<String, List<ProjectAttrValue>> rows, List<String> details) {

        public boolean changes() {
            return !rows.isEmpty();
        }
    }

    /** The attributes in effect of a project with the version of the project: what a caller that changes them later hands back. */
    public record VersionedAttributes(long version, ProjectAttributes attributes) {
    }

    private static final int DEFAULT_MULTI_MAX = 10;
    private static final int DEFAULT_SORT_ORDER = 100;

    private final ProjectAttrRepository attrs;
    private final ProjectRepository projects;
    private final ProjectPinner pinner;
    private final CommonCodeRepository codes;
    private final WorkRuleEnforcementPolicy rulesPolicy;
    private final OwnerAuditWriter audit;
    private final TestStandings testStandings;
    private final Clock clock;

    /** Every definition, in the order of display. */
    @Transactional(readOnly = true)
    public List<ProjectAttrDef> definitions() {
        return attrs.definitions();
    }

    /** The attributes in effect of one project. */
    @Transactional(readOnly = true)
    public ProjectAttributes of(String projectId) {
        ProjectId id = ProjectId.of(projectId);
        return new ProjectAttributes(id.value(), attrs.definitions(), attrs.values(id.value()));
    }

    /**
     * The attributes in effect of one project with the version of the project. The version is read first: a change in between
     * leaves a version that is older than the values, which refuses the next change, and never a newer one.
     *
     * @throws LookupException NOT_FOUND when there is no such project
     */
    @Transactional(readOnly = true)
    public VersionedAttributes read(String projectId) {
        Project project = existing(projectId);
        return new VersionedAttributes(project.version(), of(project.id().value()));
    }

    /**
     * As {@link #set} for a caller that changes what it read: without the version that it read, the change is refused.
     *
     * @return the attributes and the version after the change
     * @throws ValidationException VALIDATION_FAILED on {@code version} when it is missing
     */
    public VersionedAttributes change(String projectId, List<ProjectAttrInput> inputs, @Nullable Long version,
            OwnerIdentity actor) {
        if (version == null) {
            throw ValidationException.invalid("version", ValidationReason.REQUIRED);
        }
        set(projectId, inputs, version, actor);
        return read(projectId);
    }

    private Project existing(String projectId) {
        return projects.findById(ProjectId.of(projectId))
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("project", projectId)));
    }

    /** The attributes in effect of every project, by project id; a project without stored values has the defaults. */
    @Transactional(readOnly = true)
    public Map<String, ProjectAttributes> all(List<String> projectIds) {
        List<ProjectAttrDef> definitions = attrs.definitions();
        Map<String, List<ProjectAttrValue>> stored = attrs.allValues();
        Map<String, ProjectAttributes> all = new LinkedHashMap<>();
        for (String projectId : projectIds) {
            all.put(projectId, new ProjectAttributes(projectId, definitions, stored.getOrDefault(projectId, List.of())));
        }
        return all;
    }

    /**
     * Sets the values of some attributes of a project, each attribute replaced as a whole (an input without values clears it, so
     * the default is in effect again). Raises the version of the project, but only while it still has {@code version} (the
     * version now when {@code null}), and records the change in the audit trail of the owner. An older {@code version} is refused
     * also when the values that are given are the stored ones.
     *
     * @throws ConflictException CONCURRENT_MODIFICATION when the project changed after {@code version} was read
     */
    public boolean set(String projectId, @Nullable List<ProjectAttrInput> inputs, @Nullable Long version,
            OwnerIdentity actor) {
        Project project = existing(projectId);
        ValuesPlan plan = plan(project.id().value(), inputs, false);
        long expected = version != null ? version : project.version();
        if (expected != project.version()) {
            throw changedSince(project.id());
        }
        if (!plan.changes()) {
            return false;
        }
        if (!projects.touch(project.id(), expected)) {
            throw changedSince(project.id());
        }
        plannedRulesEnforce(plan).ifPresent(
                enforce -> rulesPolicy.requireConsistentAfterProjectLock(project.id(), enforce));
        write(plan);
        refreshStandingsIfAffected(plan);
        audit.record(actor, OwnerAction.PROJECT_EDITED, project.id().value(), String.join(", ", plan.details()));
        return true;
    }

    private static ConflictException changedSince(ProjectId project) {
        return new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("project", project.value()));
    }

    /**
     * Returns the target {@link RulesEnforce} if {@code plan} alters {@code rules_enforce} (the default when it clears the
     * value), or empty otherwise. The caller holds the lock of the project.
     */
    public Optional<RulesEnforce> plannedRulesEnforce(@Nullable ValuesPlan plan) {
        if (plan == null || !plan.rows().containsKey(ProjectAttrDef.RULES_ENFORCE)) {
            return Optional.empty();
        }
        List<ProjectAttrValue> next = plan.rows().get(ProjectAttrDef.RULES_ENFORCE);
        if (next.isEmpty()) {
            return Optional.of(rulesPolicy.defaultAfterProjectLock());
        }
        return Optional.of(Optional.ofNullable(next.getFirst().code()).map(CodeValue::value).map(RulesEnforce::parseStored)
                .orElse(RulesEnforce.NONE));
    }

    /**
     * Checks the inputs against the definitions and the values that the project holds, and works out what would change. A new
     * project ({@code adding}) must give every required attribute; an attribute that is given twice, unknown or retired is
     * refused. Nothing is written.
     */
    @Transactional(readOnly = true)
    public ValuesPlan plan(String projectId, @Nullable List<ProjectAttrInput> inputs, boolean adding) {
        Map<String, ProjectAttrDef> definitions = new LinkedHashMap<>();
        for (ProjectAttrDef def : attrs.definitions()) {
            definitions.put(def.name(), def);
        }
        List<ProjectAttrValue> current = adding ? List.of() : attrs.values(projectId);
        Map<String, List<ProjectAttrValue>> rows = new LinkedHashMap<>();
        List<String> details = new ArrayList<>();
        java.util.Set<String> given = new java.util.HashSet<>();
        for (ProjectAttrInput input : inputs == null ? List.<ProjectAttrInput>of() : inputs) {
            String field = "attributes." + input.attr();
            if (!given.add(input.attr())) {
                throw ValidationException.invalid("attributes", ValidationReason.LISTED_TWICE, input.attr());
            }
            ProjectAttrDef def = definitions.get(input.attr());
            if (def == null || !def.active()) {
                throw ValidationException.invalid(field, ValidationReason.UNKNOWN_VALUE, input.attr());
            }
            CodeCatalog catalog = def.codeGroup() == null ? null : codes.catalog(def.codeGroup());
            List<ProjectAttrValue> held = current.stream().filter(row -> Objects.equals(row.attr(), def.name())).toList();
            List<ProjectAttrValue> next = input.rows(def, catalog, held);
            if (Objects.equals(ProjectAttrDef.RULES_ENFORCE, def.name())) {
                String code = next.isEmpty() || next.getFirst().code() == null ? null : next.getFirst().code().value();
                RulesEnforce.parseStored(code);
            }
            if (!next.isEmpty()) {
                requirePercentage(field, def.name(), next.getFirst().display());
            }
            if (!sameRows(held, next)) {
                rows.put(def.name(), next);
                details.add(def.name() + "=" + display(next));
            }
        }
        if (adding) {
            for (ProjectAttrDef def : definitions.values()) {
                if (def.active() && def.required() && def.defaultValue() == null && !given.contains(def.name())) {
                    throw ValidationException.invalid("attributes." + def.name(), ValidationReason.REQUIRED);
                }
            }
        }
        return new ValuesPlan(projectId, rows, details);
    }

    /** Stores the rows of a plan (in the transaction of the caller, which also raised the version of the project). */
    public void write(ValuesPlan plan) {
        for (Map.Entry<String, List<ProjectAttrValue>> entry : plan.rows().entrySet()) {
            attrs.replace(plan.projectId(), entry.getKey(), entry.getValue(), AuthorId.OWNER, clock.instant());
        }
    }

    /** Refreshes stored milestone test standings when {@code plan} alters {@code test_cases} or {@code test_ci_gate}. */
    public void refreshStandingsIfAffected(@Nullable ValuesPlan plan) {
        if (plan != null && plan.rows().keySet().stream().anyMatch(ProjectAttributeService::movesStandings)) {
            testStandings.refreshAllForProject(plan.projectId());
        }
    }

    /** The minimums of the code coverage are percentages from 1 to 100; a project without a value has none. */
    private static void requirePercentage(String field, String attr, @Nullable String value) {
        if (value == null || !List.of(ProjectAttrDef.COVERAGE_LINE_MIN, ProjectAttrDef.COVERAGE_BRANCH_MIN).contains(attr)) {
            return;
        }
        long percentage = Long.parseLong(value);
        if (percentage < 1 || percentage > 100) {
            throw ValidationException.invalid(field, ValidationReason.OUT_OF_RANGE, "1", "100");
        }
    }

    /** Whether the value of the attribute decides which results the stored milestone test standings count. */
    private static boolean movesStandings(String attr) {
        return Objects.equals(ProjectAttrDef.TEST_CI_GATE, attr) || Objects.equals(ProjectAttrDef.TEST_CASES, attr);
    }

    /**
     * Locks every project for a change of the default of {@code attr} and returns those that follow it. A write that counts
     * results holds the lock of its project, so it has ended with the old default or starts with the new one.
     */
    private List<ProjectId> pinFollowers(String attr) {
        projects.findAllByOrderByCode().stream().map(Project::id).sorted(LockOrder.PROJECT).forEach(pinner::pin);
        return attrs.projectsFollowingDefault(attr);
    }

    /**
     * Adds a definition, or changes the one of that name. The {@code version} says which of the two the caller means: without
     * one the name must be free, so an add never changes a definition that is there; with one the definition must be there and
     * still have that version, also when the change would write nothing. A system attribute keeps its type, code group and number of values; a definition that projects
     * hold values of keeps its type and code group too. A new default that decides which test results count is applied to the
     * stored standings of every project that follows it, in the same transaction.
     *
     * @throws ValidationException SYSTEM_ATTRIBUTE when a change would alter the form of a system attribute
     * @throws LookupException NOT_FOUND when the definition to change is not there
     * @throws ConflictException VERSION_CONFLICT when the definition changed after it was read; DUPLICATE_KEY when the name to
     *         add is taken, also by another call at the same moment
     */
    public ProjectAttrDef define(DefinitionCommand command, OwnerIdentity actor) {
        String name = ProjectAttrDef.checkedName("attr_name", command.name());
        Long version = command.version();
        return version == null ? add(command, name, actor) : change(command, name, version, actor);
    }

    private ProjectAttrDef add(DefinitionCommand command, String name, OwnerIdentity actor) {
        if (attrs.findDefinition(name).isPresent()) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("project_attribute", name));
        }
        ProjectAttrDef created = build(command, name, null);
        requireShowWhen(created);
        try {
            attrs.insertDefinition(created);
        } catch (DuplicateKeyException duplicate) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("project_attribute", name), duplicate);
        }
        audit.record(actor, OwnerAction.PROJECT_ATTR_DEF, name, "added " + describe(created));
        return created;
    }

    private ProjectAttrDef change(DefinitionCommand command, String name, long expected, OwnerIdentity actor) {
        ProjectAttrDef current = attrs.findDefinition(name).orElseThrow(
                () -> new LookupException(LookupCode.NOT_FOUND, List.of("project attribute", name)));
        if (expected != current.version()) {
            throw Rows.versionConflict("project_attr_def", name, expected, current.version());
        }
        ProjectAttrDef wanted = build(command, name, current);
        if (Objects.equals(wanted, current)) {
            return current;
        }
        if (current.system() && !current.sameForm(wanted)) {
            throw ValidationException.invalid("attr_name", ValidationReason.SYSTEM_ATTRIBUTE);
        }
        if ((current.type() != wanted.type() || current.codeGroup() != wanted.codeGroup()
                || (current.multi() && !wanted.multi())) && attrs.inUse(name)) {
            throw ValidationException.invalid("val_type", ValidationReason.EXISTS_ONLY_FOR, ErrorPhrase.UNUSED_ATTRIBUTE.text());
        }
        requireShowWhen(wanted);
        if (Objects.equals(ProjectAttrDef.RULES_ENFORCE, name)) {
            rulesPolicy.requireDefaultAllowed(wanted);
        }
        requirePercentage("default_val", name, wanted.defaultValue());
        List<ProjectId> followers = movesStandings(name) && !Objects.equals(current.defaultValue(), wanted.defaultValue())
                ? pinFollowers(name) : List.of();
        if (!attrs.updateDefinition(wanted, expected)) {
            long now = attrs.findDefinition(name).map(ProjectAttrDef::version).orElse(-1L);
            throw Rows.versionConflict("project_attr_def", name, expected, now);
        }
        followers.forEach(project -> testStandings.refreshAllForProject(project.value()));
        audit.record(actor, OwnerAction.PROJECT_ATTR_DEF, name, "changed " + describe(wanted));
        return attrs.findDefinition(name).orElseThrow();
    }

    private ProjectAttrDef build(DefinitionCommand command, String name, @Nullable ProjectAttrDef current) {
        AttributeFormat type = VisibleText.isBlank("val_type", command.type())
                ? (current != null ? current.type() : AttributeFormat.TEXT)
                : Tokens.parse("val_type", command.type(), AttributeFormat.values());
        CodeGroup group = type != AttributeFormat.CODE ? null
                : VisibleText.isBlank("code_group", command.codeGroup())
                        ? (current != null ? current.codeGroup() : null)
                        : Tokens.parse("code_group", command.codeGroup(), CodeGroup.values());
        boolean multi = command.multi() != null ? command.multi() : current != null && current.multi();
        boolean main = command.main() != null ? command.main() : current != null && current.marksMainCode();
        boolean required = command.required() != null ? command.required() : current != null && current.required();
        int maxCount = command.maxCount() != null ? command.maxCount()
                : current != null && current.multi() == multi ? current.maxCount() : multi ? DEFAULT_MULTI_MAX : 1;
        int sort = command.sortOrder() != null ? command.sortOrder()
                : current != null ? current.sortOrder() : DEFAULT_SORT_ORDER;
        CodeState state = VisibleText.isBlank("state", command.state())
                ? (current != null ? current.state() : CodeState.ACTIVE)
                : Tokens.parse("state", command.state(), CodeState.values());
        String nameKo = command.nameKo() != null ? command.nameKo() : current != null ? current.nameKo() : null;
        String nameEn = command.nameEn() != null ? command.nameEn() : current != null ? current.nameEn() : null;
        String defaultValue = command.defaultValue() != null ? command.defaultValue()
                : current != null ? current.defaultValue() : null;
        String showWhen = command.showWhen() != null ? command.showWhen() : current != null ? current.showWhen() : null;
        return ProjectAttrDef.of(name, nameKo, nameEn, type, group, multi, main, required,
                current != null && current.system(), maxCount, defaultValue, showWhen, sort, state,
                current != null ? current.version() : 0L, current != null ? current.createdBy() : AuthorId.OWNER,
                current != null ? current.createdAt() : clock.instant());
    }

    /** {@code show_when} names an existing FLAG attribute. */
    private void requireShowWhen(ProjectAttrDef def) {
        if (def.showWhen() == null) {
            return;
        }
        Optional<ProjectAttrDef> flag = attrs.findDefinition(def.showWhen());
        if (flag.isEmpty() || flag.orElseThrow().type() != AttributeFormat.FLAG) {
            throw ValidationException.invalid("show_when", ValidationReason.UNKNOWN_VALUE, def.showWhen());
        }
    }

    private static boolean sameRows(List<ProjectAttrValue> held, List<ProjectAttrValue> next) {
        return held.size() == next.size() && Objects.equals(new java.util.HashSet<>(held), new java.util.HashSet<>(next));
    }

    private static String display(List<ProjectAttrValue> rows) {
        if (rows.isEmpty()) {
            return "";
        }
        List<String> values = new ArrayList<>();
        for (ProjectAttrValue row : rows.stream().sorted((a, b) -> Boolean.compare(b.isMainCode(), a.isMainCode())).toList()) {
            values.add(row.code() == null ? AuditDetail.quoted(row.display()) : row.display());
        }
        return String.join(",", values);
    }

    private static String describe(ProjectAttrDef def) {
        return "type=" + def.type().name() + (def.codeGroup() == null ? "" : ", code_group=" + def.codeGroup().name())
                + ", multi=" + def.multi() + ", required=" + def.required() + ", state=" + def.state().name()
                + (Objects.toString(def.defaultValue(), "").isEmpty() ? "" : ", default=" + def.defaultValue());
    }
}
