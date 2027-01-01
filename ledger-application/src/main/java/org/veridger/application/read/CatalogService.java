// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.tests.MilestoneVerdicts;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.DefaultProjectRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.WorkRuleReadRepository.HeadRow;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrValue;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.MilestoneReadinessState;
import org.veridger.domain.rule.StateGroup;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/** The projects and the common codes, in pages. Both lists are short; the page is cut from the ordered list. */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class CatalogService {

    public record ProjectsQuery(@Nullable Number maxRows, @Nullable String cursor, @Nullable String project,
            @Nullable String displayName) {
        public static ProjectsQuery of(@Nullable Number maxRows, @Nullable String cursor) {
            return new ProjectsQuery(maxRows, cursor, null, null);
        }
    }

    /** Filters of the code list: the group, and whether retired codes are listed too (by default they are not). */
    public record CodesQuery(@Nullable String group, @Nullable Boolean includeInactive, @Nullable Number maxRows,
            @Nullable String cursor) {
    }

    /** One state of a kind of record, with the kind it belongs to. */
    public record KindState(StateGroup group, StateGroup.State state) {
    }

    /** A page of the common codes and the states of records that go with it. */
    public record CodesWithStates(Page<CodeView> page, List<KindState> states) {

        public CodesWithStates {
            states = List.copyOf(states);
        }
    }

    /**
     * A project as listed. {@code verificationRequired} tells whether the completion of its issues and tasks needs a passing
     * verification record. {@code attributes} are the values in effect of its attributes (stored, else the default), by name;
     * {@code testsEnabled} whether it manages test cases and {@code testGate} whether its test gate is on.
     */
    public record ProjectView(String id, String code, String title, @JsonIgnore String displayName,
            @JsonIgnore boolean active, @JsonIgnore long version, @JsonIgnore boolean verificationRequired,
            @JsonIgnore Map<String, List<String>> attributes, @JsonIgnore boolean testsEnabled,
            @JsonIgnore boolean testGate, @JsonIgnore long rulesRev, @JsonIgnore @Nullable String rulesSha256,
            @JsonIgnore String rulesEnforce, @JsonIgnore boolean defaultProject) {

        public ProjectView(String id, String code, String title, String displayName, boolean active, long version,
                boolean verificationRequired, @Nullable Map<String, List<String>> attributes, boolean testsEnabled,
                boolean testGate, long rulesRev, @Nullable String rulesSha256, String rulesEnforce,
                boolean defaultProject) {
            this.id = id;
            this.code = code;
            this.title = title;
            this.displayName = displayName;
            this.active = active;
            this.version = version;
            this.verificationRequired = verificationRequired;
            this.attributes = attributes == null ? Map.of() : attributes;
            this.testsEnabled = testsEnabled;
            this.testGate = testGate;
            this.rulesRev = rulesRev;
            this.rulesSha256 = rulesSha256;
            this.rulesEnforce = rulesEnforce;
            this.defaultProject = defaultProject;
        }

        public static ProjectView of(String id, String code, String title, String displayName, boolean active, long version,
                boolean verificationRequired, @Nullable Map<String, List<String>> attributes, boolean testsEnabled,
                boolean testGate, long rulesRev, @Nullable String rulesSha256, String rulesEnforce) {
            return new ProjectView(id, code, title, displayName, active, version, verificationRequired, attributes, testsEnabled,
                    testGate, rulesRev, rulesSha256, rulesEnforce, false);
        }

        public static ProjectView of(String id, String code, String title, String displayName, boolean active, long version,
                boolean verificationRequired, @Nullable Map<String, List<String>> attributes, boolean testsEnabled,
                boolean testGate) {
            return new ProjectView(id, code, title, displayName, active, version, verificationRequired, attributes, testsEnabled,
                    testGate, 0L, null, "NONE", false);
        }

        public static ProjectView of(String id, String code, String title, String displayName, boolean active, long version,
                boolean verificationRequired) {
            return new ProjectView(id, code, title, displayName, active, version, verificationRequired, Map.of(), false, false, 0L, null,
                    "NONE", false);
        }

        public static ProjectView of(String id, String code, String title, String displayName, boolean active, long version) {
            return ProjectView.of(id, code, title, displayName, active, version, true);
        }

        public static ProjectView of(String id, String code, String title, String displayName, long version) {
            return ProjectView.of(id, code, title, displayName, true, version);
        }
    }

    /**
     * A milestone of a project listing; the milestones of a project are listed by {@code sortOrder}, the first first.
     * {@code version} is what a change of the milestone names as the version it was decided on. {@code openEarlier} counts the
     * open items of earlier milestones that neither this milestone nor a later one holds. {@code readinessState},
     * {@code testsUnmet} and {@code uncheckedRecords} are the verdict that the change of its status is decided on.
     */
    public record MilestoneView(String milestoneId, String name, long sortOrder, @Nullable String description,
            String status, long openIssues, long totalIssues, long openSpecs, long totalSpecs, long openTasks,
            long totalTasks, long closedUnverified, long version, long openEarlier, MilestoneReadinessState readinessState,
            long testsUnmet, long uncheckedRecords) {}

    /** A project as listed with its milestones; {@code milestones} is {@code null} when not requested. */
    public record ProjectListing(ProjectView project, @Nullable List<MilestoneView> milestones) {
    }

    /**
     * A code as listed; {@code direction} is how a relation of the code keeps its two ends (CANONICAL outside RELATION_KIND).
     * {@code attributes} are the attribute slots that have a value, by column ({@code atrb01} ...).
     */
    public record CodeView(String group, String code, String nameKo, String nameEn, @Nullable String descriptionKo,
            @Nullable String descriptionEn, int sortOrder, CodeState state, CodeDirection direction,
            Map<String, String> attributes) {

        public CodeView(String group, String code, String nameKo, String nameEn, @Nullable String descriptionKo,
                @Nullable String descriptionEn, int sortOrder, CodeState state, CodeDirection direction,
                @Nullable Map<String, String> attributes) {
            this.group = group;
            this.code = code;
            this.nameKo = nameKo;
            this.nameEn = nameEn;
            this.descriptionKo = descriptionKo;
            this.descriptionEn = descriptionEn;
            this.sortOrder = sortOrder;
            this.state = state;
            this.direction = direction;
            this.attributes = attributes == null ? Map.of() : attributes;
        }

        public static CodeView of(String group, String code, String nameKo, String nameEn, @Nullable String descriptionKo,
                @Nullable String descriptionEn, int sortOrder, CodeState state, CodeDirection direction) {
            return new CodeView(group, code, nameKo, nameEn, descriptionKo, descriptionEn, sortOrder, state, direction, Map.of());
        }
    }

    private final ProjectRepository projects;
    private final CommonCodeRepository codes;
    private final Cursors cursors;
    private final MilestoneRepository milestones;
    private final VerificationRepository verifications;
    private final ProjectAttrRepository attributes;
    private final WorkRuleReadRepository workRules;
    private final DefaultProjectRepository defaultProject;
    private final MilestoneVerdicts verdicts;

    /** The definitions of the project attributes, in the order of display. */
    public List<ProjectAttrDef> attributeDefinitions() {
        return attributes.definitions();
    }

    public Map<String, List<MilestoneView>> milestonesByProject(List<ProjectView> projects, boolean includeInactive) {
        return milestones.readinessForProjects(projects.stream().map(ProjectView::id).toList(), includeInactive)
                .entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey,
                        e -> verdicts.of(e.getKey(), e.getValue()).stream().map(CatalogService::milestoneView).toList()));
    }

    private static MilestoneView milestoneView(MilestoneVerdicts.Verdict verdict) {
        MilestoneRepository.Readiness r = verdict.row();
        return new MilestoneView(r.id(), r.name(), r.sortOrder(), r.description(), r.status().name(), r.openIssues(),
                r.totalIssues(), r.openSpecs(), r.totalSpecs(), r.openTasks(), r.totalTasks(), r.closedUnverified(),
                r.version(), r.openEarlier(), verdict.state(), r.testsUnmet(), verdict.unchecked().size());
    }

    public Page<ProjectListing> projectListing(ProjectsQuery q, @Nullable Boolean includeMilestones) {
        return projectListing(q, includeMilestones, false);
    }

    /**
     * One page of projects, each with its milestones and readiness summary when {@code includeMilestones} is true.
     */
    public Page<ProjectListing> projectListing(ProjectsQuery q, @Nullable Boolean includeMilestones,
            @Nullable Boolean includeInactive) {
        return projectListing(q, includeMilestones, includeInactive, null);
    }

    /**
     * One page of projects narrowed to {@code allowedProjects} when non-null (null: unrestricted console view), each
     * with its milestones and readiness summary when {@code includeMilestones} is true.
     */
    public Page<ProjectListing> projectListing(ProjectsQuery q, @Nullable Boolean includeMilestones,
            @Nullable Boolean includeInactive, @Nullable Set<ProjectId> allowedProjects) {
        Page<ProjectView> page = projects(q, allowedProjects);
        Map<String, List<MilestoneView>> byProject = Boolean.TRUE.equals(includeMilestones)
                ? milestonesByProject(page.items(), Boolean.TRUE.equals(includeInactive)) : null;
        List<ProjectListing> listed = page.items().stream()
                .map(p -> new ProjectListing(p, byProject == null ? null : byProject.getOrDefault(p.id(), List.of())))
                .toList();
        return new Page<>(listed, page.truncated(), page.nextCursor(), page.matchingCount());
    }

    /** One page of projects (as {@link #projectListing(ProjectsQuery, Boolean, Boolean)}) and the attribute definitions when asked. */
    public record ProjectCatalog(Page<ProjectListing> page, @Nullable List<ProjectAttrDef> definitions) {
    }

    /**
     * One page of projects with their milestones when {@code includeMilestones} is true, and every attribute definition
     * (retired ones included) when {@code includeAttributeDefs} is true; otherwise {@code definitions} is null.
     */
    public ProjectCatalog projectCatalog(ProjectsQuery q, @Nullable Boolean includeMilestones,
            @Nullable Boolean includeInactive, @Nullable Boolean includeAttributeDefs) {
        return projectCatalog(q, includeMilestones, includeInactive, includeAttributeDefs, null);
    }

    /** Same as {@link #projectCatalog(ProjectsQuery, Boolean, Boolean, Boolean)}, narrowed to {@code allowedProjects}. */
    public ProjectCatalog projectCatalog(ProjectsQuery q, @Nullable Boolean includeMilestones,
            @Nullable Boolean includeInactive, @Nullable Boolean includeAttributeDefs,
            @Nullable Set<ProjectId> allowedProjects) {
        return new ProjectCatalog(projectListing(q, includeMilestones, includeInactive, allowedProjects),
                Boolean.TRUE.equals(includeAttributeDefs) ? attributes.definitions() : null);
    }

    public String projectName(ProjectId id) {
        return projects.findById(id).map(Project::displayName).orElse(id.value());
    }

    /** The display name of every project by its ID, read without what else {@link #projects} tells of one. */
    public Map<String, String> projectNames() {
        return projects.findAllByOrderByCode().stream()
                .collect(Collectors.toUnmodifiableMap(project -> project.id().value(), Project::displayName));
    }

    /** Whether there is a project of this ID; a text that no ID can be names none. */
    public boolean projectExists(String id) {
        return ProjectId.FORMAT.matcher(id).matches() && projects.existsById(ProjectId.of(id));
    }

    public Page<ProjectView> projects(ProjectsQuery q) {
        return projects(q, null);
    }

    public Page<ProjectView> projects(ProjectsQuery q, @Nullable Set<ProjectId> allowedProjects) {
        MaxRows maxRows = cursors.maxRows(q.maxRows());
        ProjectId id = q.project() == null ? null : ProjectId.of(q.project());
        String name = TextRule.PROJECT_NAME.optional(q.displayName());
        String term = name == null ? "" : name.toLowerCase(Locale.ROOT);
        Object baseCriteria = id == null && term.isEmpty() ? "projects" : List.of(id == null ? "" : id.value(), term);
        Object criteria = allowedProjects == null ? baseCriteria
                : List.of(baseCriteria, allowedProjects.stream().map(ProjectId::value).sorted().toList());
        List<Project> loaded = projects.findAllByOrderByCode();
        List<Project> all = allowedProjects == null ? loaded
                : loaded.stream().filter(p -> allowedProjects.contains(p.id())).toList();
        Predicate<Project> shown = p -> (id == null || Objects.equals(p.id(), id))
                && p.displayName().toLowerCase(Locale.ROOT).contains(term);
        List<Project> listed = all.stream().filter(shown).toList();
        Function<Project, String> key = p -> p.code().value();
        int start = cursors.decode(q.cursor(), PageCursor.Kind.PROJECTS, criteria)
                .map(after -> startAfter(all, shown, key, after)).orElse(0);
        java.util.Set<String> withoutVerification = verifications.projectsWithoutVerification();
        List<ProjectAttrDef> definitions = attributes.definitions();
        Map<String, List<ProjectAttrValue>> stored = attributes.allValues();
        Map<String, HeadRow> heads = workRules.findAllHeads();
        Optional<String> defaultId = defaultProject.findDefaultProjectId();
        return slice(listed, start, maxRows, PageCursor.Kind.PROJECTS, criteria, key, p -> {
            ProjectAttributes attrs = new ProjectAttributes(p.id().value(), definitions,
                    stored.getOrDefault(p.id().value(), List.of()));
            HeadRow head = heads.get(p.id().value());
            long rulesRev = head == null ? 0L : head.revNo();
            String rulesSha = head == null ? null : head.sha256();
            boolean isDefault = p.isActive() && defaultId.filter(p.id().value()::equals).isPresent();
            return new ProjectView(p.id().value(), p.code().value(), p.title(), p.displayName(), p.isActive(),
                    p.version(), !withoutVerification.contains(p.id().value()), attrs.effective(), attrs.testsEnabled(),
                    attrs.testGate(), rulesRev, rulesSha, attrs.rulesEnforce().name(), isDefault);
        });
    }

    public CodesWithStates codesWithStates(CodesQuery q) {
        Page<CodeView> page = codes(q);
        // The states are few and fixed, so they are given whole, with the first page only.
        if (!VisibleText.isBlank("cursor", q.cursor())) {
            return new CodesWithStates(page, List.of());
        }
        List<StateGroup> groups = VisibleText.isBlank("group", q.group()) ? List.of(StateGroup.values())
                : Tokens.find(q.group(), StateGroup.values()).stream().toList();
        return new CodesWithStates(page, groups.stream()
                .flatMap(group -> group.states().stream().map(state -> new KindState(group, state))).toList());
    }

    public Page<CodeView> codes(CodesQuery q) {
        // A group of record states holds no common code; the caller lists the states from their enumeration.
        if (Tokens.find(q.group(), StateGroup.values()).isPresent()) {
            // no page of such a group gives a cursor, so one that is sent is refused here as it is for the other groups
            cursors.decode(q.cursor(), PageCursor.Kind.CODES, String.valueOf(q.group()));
            return Page.of(List.of(), false, null);
        }
        CodeGroup group = VisibleText.isBlank("group", q.group()) ? null
                : Tokens.parse("group", q.group(), CodeGroup.values());
        boolean inactive = q.includeInactive() != null && q.includeInactive();
        MaxRows maxRows = cursors.maxRows(q.maxRows());
        Object criteria = List.of(String.valueOf(group), inactive);
        List<CommonCode> all = group == null
                ? codes.catalogs().values().stream().flatMap(catalog -> catalog.entries().stream()).toList()
                : codes.catalog(group).entries();
        Predicate<CommonCode> shown = c -> inactive || c.state() == CodeState.ACTIVE;
        List<CommonCode> listed = all.stream().filter(shown).toList();
        Function<CommonCode, String> key = c -> c.group().name() + ":" + c.code().value();
        int start = cursors.decode(q.cursor(), PageCursor.Kind.CODES, criteria)
                .map(after -> startAfter(all, shown, key, after)).orElse(0);
        return slice(listed, start, maxRows, PageCursor.Kind.CODES, criteria, key,
                c -> new CodeView(c.group().name(), c.code().value(), c.nameKo(), c.nameEn(), c.descriptionKo(),
                        c.descriptionEn(), c.sortOrder(), c.state(), c.direction(), c.attributes().present()));
    }

    /**
     * The index, in the list of the rows that are shown, of the first row after the row the cursor names. The place of that row
     * is looked up in the whole ordered list: a code that was retired after the page was read has left the shown list but
     * still has its place, so the rows after it are not lost. A row that the whole list does not have is a damaged cursor,
     * never the end of the list.
     *
     * @throws ValidationException VALIDATION_FAILED on {@code cursor} (CURSOR_DAMAGED)
     */
    private static <T> int startAfter(List<T> ordered, Predicate<T> shown, Function<T, String> key,
            Cursors.Position after) {
        int shownUpToRow = 0;
        for (T row : ordered) {
            if (shown.test(row)) {
                shownUpToRow++;
            }
            if (Objects.equals(key.apply(row), after.id())) {
                return shownUpToRow;
            }
        }
        throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED);
    }

    /** The items from {@code start} (by key, in list order), at most max rows, with the cursor when more follow. */
    private <T, R> Page<R> slice(List<T> ordered, int start, MaxRows maxRows, PageCursor.Kind kind, Object criteria,
            Function<T, String> key, Function<T, R> view) {
        int end = start + Math.min(maxRows.value(), ordered.size() - start);
        List<R> items = ordered.subList(start, end).stream().map(view).toList();
        boolean more = end < ordered.size();
        String next = more ? cursors.encode(kind, criteria, null, key.apply(ordered.get(end - 1))) : null;
        return Page.of(items, more, next);
    }
}
