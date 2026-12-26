// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.admin.ProjectAttributeService.VersionedAttributes;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.value.OwnerIdentity;

/**
 * The projects as JSON: the addition of a project, and the values of its attributes. A change of the attributes names the version
 * of the project that the caller read and replaces only the attributes that it names.
 */
@RestController
@RequiredArgsConstructor
public class ProjectsApiController {

    /**
     * The values of one attribute of a request; an empty list clears it. {@code values} has to be there, so that a request that
     * forgot them does not clear the attribute.
     */
    public record AttributeValues(@Nullable String name, @Nullable List<@Nullable String> values, @Nullable String main) {

        static List<ProjectAttrInput> inputs(@Nullable List<@Nullable AttributeValues> attributes) {
            if (attributes == null) {
                throw ValidationException.invalid("attributes", ValidationReason.REQUIRED);
            }
            List<ProjectAttrInput> inputs = new ArrayList<>();
            for (AttributeValues attribute : attributes) {
                String path = "attributes[" + inputs.size() + "]";
                if (attribute == null || attribute.name() == null) {
                    throw ValidationException.invalid(path + ".name", ValidationReason.REQUIRED);
                }
                if (attribute.values() == null) {
                    throw ValidationException.invalid(path + ".values", ValidationReason.REQUIRED);
                }
                inputs.add(new ProjectAttrInput(attribute.name(), attribute.values(), attribute.main()));
            }
            return inputs;
        }
    }

    /** A project to add; the service checks every value. Without a {@code displayName} the project is shown by its code. */
    public record NewProject(@LedgerField("project_id") @Nullable String id,
            @LedgerField("project_code") @Nullable String code, @LedgerField("project_title") @Nullable String title,
            @LedgerField("project_name") @Nullable String displayName, @Nullable List<@Nullable AttributeValues> attributes) {

        ProjectCommand command() {
            return new ProjectCommand(id, code, title, displayName,
                    attributes == null ? List.of() : AttributeValues.inputs(attributes));
        }
    }

    public record ChangedAttributes(@Nullable Long version, @Nullable List<@Nullable AttributeValues> attributes) {

        List<ProjectAttrInput> inputs() {
            return AttributeValues.inputs(attributes);
        }
    }

    public record ProjectView(String id, String code, String title, String displayName, boolean active, long version) {

        static ProjectView of(Project project) {
            return new ProjectView(project.id().value(), project.code().value(), project.title(), project.displayName(),
                    project.isActive(), project.version());
        }
    }

    /** The values of one attribute in effect; {@code byDefault} when the project stores none and the default applies. */
    public record AttributeView(String name, List<String> values, @Nullable String main, boolean byDefault) {
    }

    /** The attributes that a project can have now (a retired definition is left out) and the version that a change names. */
    public record AttributesView(String project, long version, List<AttributeView> attributes) {

        static AttributesView of(VersionedAttributes read) {
            ProjectAttributes held = read.attributes();
            Map<String, List<String>> effective = held.effective();
            return new AttributesView(held.projectId(), read.version(), held.definitions().stream()
                    .filter(ProjectAttrDef::active).map(ProjectAttrDef::name)
                    .map(name -> new AttributeView(name, effective.getOrDefault(name, List.of()),
                            held.mainCode(name).orElse(null), held.storedOf(name).isEmpty()))
                    .toList());
        }
    }

    private final ProjectService projects;
    private final ProjectAttributeService attributes;

    @PostMapping("/api/projects")
    @ResponseStatus(HttpStatus.CREATED)
    ProjectView add(@RequestBody NewProject body, OwnerIdentity actor) {
        return ProjectView.of(projects.add(body.command(), actor));
    }

    @GetMapping("/api/projects/{projectId}/attributes")
    AttributesView attributes(@PathVariable("projectId") String projectId) {
        return AttributesView.of(attributes.read(projectId));
    }

    @PatchMapping("/api/projects/{projectId}/attributes")
    AttributesView changeAttributes(@PathVariable("projectId") String projectId, @RequestBody ChangedAttributes body,
            OwnerIdentity actor) {
        return AttributesView.of(attributes.change(projectId, body.inputs(), body.version(), actor));
    }
}
