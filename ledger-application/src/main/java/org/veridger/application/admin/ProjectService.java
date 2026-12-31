// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.workrule.WorkRuleEnforcementPolicy;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.database.repository.DefaultProjectRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TextRule;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/**
 * Projects, used by the admin web and the CLI. A new project is stamped {@code user:owner} and starts at 0; who added it
 * is recorded in the audit trail of the owner (an audit row is written in the transaction of the insert).
 */
@Service
@Transactional
@Validated
@RequiredArgsConstructor
public class ProjectService {

    /**
     * A project to add: id, code (the prefix of its issue, spec, and task ids), title and the values of its attributes (an
     * attribute that is not given has its default).
     */
    public record ProjectCommand(@NotNull(message = "{reason.REQUIRED}") @Nullable String id,
            @NotNull(message = "{reason.REQUIRED}") @Nullable String code, @Nullable String title, @Nullable String displayName,
            List<ProjectAttrInput> attributes) {

        public ProjectCommand(@Nullable String id, @Nullable String code, @Nullable String title, @Nullable String displayName,
                @Nullable List<ProjectAttrInput> attributes) {
            this.id = id;
            this.code = code;
            this.title = title;
            this.displayName = displayName;
            this.attributes = attributes == null ? List.of() : List.copyOf(attributes);
        }

        public static ProjectCommand of(@Nullable String id, @Nullable String code, @Nullable String title, @Nullable String displayName) {
            return new ProjectCommand(id, code, title, displayName, null);
        }

        public static ProjectCommand of(@Nullable String id, @Nullable String code, @Nullable String title) {
            return new ProjectCommand(id, code, title, null, null);
        }
    }

    public record RenameCommand(String id, String displayName,
            @NotNull(message = "{reason.REQUIRED}") @Nullable Long version) {
    }

    /** A change of a project; {@code attributes} names only the attributes to replace (the others stay). */
    public record EditCommand(String id, String displayName, String title, @Nullable Boolean active,
            @NotNull(message = "{reason.REQUIRED}") @Nullable Long version, List<ProjectAttrInput> attributes) {

        public EditCommand(String id, String displayName, String title, @Nullable Boolean active,
                @Nullable Long version, @Nullable List<ProjectAttrInput> attributes) {
            this.id = id;
            this.displayName = displayName;
            this.title = title;
            this.active = active;
            this.version = version;
            this.attributes = attributes == null ? List.of() : List.copyOf(attributes);
        }

        public static EditCommand of(String id, String displayName, String title, @Nullable Boolean active,
                @Nullable Long version) {
            return new EditCommand(id, displayName, title, active, version, null);
        }

        public static EditCommand of(String id, String displayName, String title, @Nullable Long version) {
            return new EditCommand(id, displayName, title, null, version, null);
        }
    }

    public record ActiveCommand(String id, @NotNull(message = "{reason.REQUIRED}") @Nullable Boolean active,
            @NotNull(message = "{reason.REQUIRED}") @Nullable Long version) {
    }

    /** Turns the rule that completions need a passing verification record on or off; {@code version} is the one the page showed. */
    public record VerificationCommand(String id, @NotNull(message = "{reason.REQUIRED}") @Nullable Boolean required,
            @NotNull(message = "{reason.REQUIRED}") @Nullable Long version) {
    }

    /** {@code shown} is the {@link Shown} of the id of the default project that the page showed (absent: there was none). */
    public record DefaultCommand(@NotNull(message = "{reason.REQUIRED}") @Nullable String id,
            @NotNull(message = "{reason.REQUIRED}") @Nullable Boolean primary,
            @NotNull(message = "{reason.REQUIRED}") @Nullable Long version, @Nullable String shown) {
    }

    private final ProjectRepository projects;
    private final ProjectPinner pinner;
    private final OwnerAuditWriter audit;
    private final VerificationRepository verifications;
    private final ProjectAttributeService attributes;
    private final WorkRuleEnforcementPolicy rulesPolicy;
    private final WorkRuleSetService workRuleSets;
    private final DefaultProjectRepository defaultProject;

    /**
     * Turns on or off the rule that the completion of an issue ({@code RESOLVED}) or a task ({@code COMPLETED}) of the project
     * needs a passing verification record or a waiver reason (on for every project unless the owner turns it off). Only the
     * owner changes it (no MCP tool does). A change raises the version of the project and is recorded in the audit trail of the
     * owner; it is refused when the project is no longer at the version of the command. A call that changes nothing writes
     * nothing.
     */
    public void setVerificationRequired(@Valid VerificationCommand command, OwnerIdentity actor) {
        ProjectId id = ProjectId.of(command.id());
        boolean required = validated(command.required());
        pinner.pin(id);
        if (!required) {
            rulesPolicy.requireVerificationDisableAllowedAfterProjectLock(id);
        }
        if (verifications.verifyRequired(id.value()) == required) {
            return;
        }
        if (!projects.touch(id, validated(command.version()))) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("project", id.value()));
        }
        verifications.setVerifyRequired(id.value(), required);
        audit.record(actor, OwnerAction.PROJECT_EDITED, id.value(), "verification_required=" + required);
    }

    /** The projects whose completions do not need a verification record. */
    @Transactional(readOnly = true)
    public java.util.Set<String> projectsWithoutVerification() {
        return verifications.projectsWithoutVerification();
    }

    /** Whether the project requires a passing verification record for the completion of its issues and tasks. */
    @Transactional(readOnly = true)
    public boolean verificationRequired(String projectId) {
        return verifications.verifyRequired(ProjectId.of(projectId).value());
    }

    public Project add(@Valid ProjectCommand command, OwnerIdentity actor) {
        ProjectId id = ProjectId.of(command.id());
        ProjectCode code = ProjectCode.of(command.code());
        Project project = Project.open(id, code, TextRule.PROJECT_TITLE.required(command.title()), command.displayName());
        if (projects.existsById(id)) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("project", id.value()));
        }
        if (projects.findByCode(code).isPresent()) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("project_code", code.value()));
        }
        ProjectAttributeService.ValuesPlan plan = attributes.plan(id.value(), command.attributes(), true);
        Project added;
        try {
            added = ScopedValue.where(org.veridger.domain.context.ActorScope.CURRENT, AuthorId.OWNER)
                    .call(() -> projects.insert(project));
        } catch (DuplicateKeyException e) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("project", id.value()), e);
        }
        attributes.write(plan);
        workRuleSets.initializeProjectWorkRules(id, code);
        String detail = "code=" + code.value()
                + (plan.details().isEmpty() ? "" : ", " + String.join(", ", plan.details()));
        audit.record(actor, OwnerAction.PROJECT_ADDED, id.value(), detail);
        return added;
    }

    public void rename(@Valid RenameCommand command, OwnerIdentity actor) {
        ProjectId id = ProjectId.of(command.id());
        String name = TextRule.PROJECT_NAME.required(command.displayName());
        Project current = projects.findById(id)
                .filter(project -> Objects.equals(project.id(), id))
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("project", id.value())));
        update(current, name, current.title(), current.isActive(), validated(command.version()), actor,
                OwnerAction.PROJECT_RENAMED, null);
    }

    public void edit(@Valid EditCommand command, OwnerIdentity actor) {
        ProjectId id = ProjectId.of(command.id());
        String name = TextRule.PROJECT_NAME.required(command.displayName());
        String title = TextRule.PROJECT_TITLE.required(command.title());
        Project current = projects.findById(id)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("project", id.value())));
        boolean nextActive = command.active() == null ? current.isActive() : command.active();
        ProjectAttributeService.ValuesPlan plan = attributes.plan(id.value(), command.attributes(), false);
        update(current, name, title, nextActive, validated(command.version()), actor, OwnerAction.PROJECT_EDITED, plan);
    }

    public void setActive(@Valid ActiveCommand command, OwnerIdentity actor) {
        ProjectId id = ProjectId.of(command.id());
        Project current = projects.findById(id)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("project", id.value())));
        boolean nextActive = validated(command.active());
        if (nextActive == current.isActive()) {
            return;
        }
        if (!projects.setActive(id, nextActive ? 1 : 0, validated(command.version()))) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("project", id.value()));
        }
        if (!nextActive) {
            defaultProject.clearIfMatches(id.value());
        }
        audit.record(actor, OwnerAction.PROJECT_EDITED, id.value(), "active=" + nextActive);
    }

    /**
     * Marks an active project as the console's default project, or clears the default designation when {@code primary} is
     * {@code false}. Locks the target project row via optimistic version check and then the row of the singleton pointer, so
     * concurrent updates never deadlock, and refuses when the default is no longer the one that the page showed.
     */
    public void setDefault(@Valid DefaultCommand command, OwnerIdentity actor) {
        ProjectId id = ProjectId.of(command.id());
        Project current = projects.findById(id)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("project", id.value())));
        boolean nextPrimary = validated(command.primary());
        long version = validated(command.version());
        if (nextPrimary && !current.isActive()) {
            throw ValidationException.invalid("active", ValidationReason.PROJECT_INACTIVE);
        }
        if (current.version() != version) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("project", id.value()));
        }
        if (!projects.pinVersion(id, version)) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("project", id.value()));
        }
        defaultProject.lock();
        String currentDefault = defaultProject.findDefaultProjectId().orElse(null);
        Shown.require(command.shown(), Shown.of(currentDefault), "default project", Objects.requireNonNullElse(currentDefault, "-"));
        if (nextPrimary == Objects.equals(currentDefault, id.value())) {
            return;
        }
        if (!projects.touch(id, version)) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("project", id.value()));
        }
        defaultProject.setDefaultProjectId(nextPrimary ? id.value() : null);
        audit.record(actor, OwnerAction.PROJECT_EDITED, id.value(), "default=" + nextPrimary);
    }

    /** A value that a command must have: the validation of the command refused it already when it was missing. */
    private static <T> T validated(@Nullable T value) {
        return Objects.requireNonNull(value);
    }

    private void update(Project current, String name, String title, boolean active, long version, OwnerIdentity actor,
            OwnerAction action, ProjectAttributeService.@Nullable ValuesPlan plan) {
        ProjectId id = current.id();
        boolean fields = !Objects.equals(name, current.displayName()) || !Objects.equals(title, current.title())
                || active != current.isActive();
        boolean values = plan != null && plan.changes();
        if (!fields && !values) {
            return;
        }
        boolean written = fields ? projects.edit(id, name, title, active ? 1 : 0, version) : projects.touch(id, version);
        if (!written) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("project", id.value()));
        }
        if (!active) {
            defaultProject.clearIfMatches(id.value());
        }
        if (values) {
            attributes.plannedRulesEnforce(plan)
                    .ifPresent(enforce -> rulesPolicy.requireConsistentAfterProjectLock(id, enforce));
            attributes.write(plan);
            attributes.refreshStandingsIfAffected(plan);
        }
        List<String> details = new ArrayList<>();
        if (fields) {
            details.add("name=" + AuditDetail.quoted(name));
            details.add("description=" + AuditDetail.quoted(title));
            details.add("active=" + active);
        }
        if (values) {
            details.addAll(plan.details());
        }
        audit.record(actor, action, id.value(), action == OwnerAction.PROJECT_RENAMED ? name : String.join(", ", details));
    }

    @Transactional(readOnly = true)
    public List<Project> list() {
        return projects.findAllByOrderByCode();
    }
}
