// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.gate;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.VisibleText;

/**
 * Fail-closed project-scoped read gate for all MCP read tools, resources, and prompts.
 *
 * <p>Every read verifies caller identity via {@link McpCallerResolver} (OAuth 2.1 {@code CallerScope} or signed
 * {@code _hostAttestation}) and checks live {@link Scope#READ} grants against {@code session_grant} BEFORE any
 * project or entity lookup, preventing both unauthorized cross-project reads and project-existence oracles.
 */
@Component
@RequiredArgsConstructor
public class ReadGate {

    /** Proven caller and the non-empty set of projects on which the caller holds live {@link Scope#READ}. */
    public record ReadSession(AuthorId author, Set<ProjectId> allowedProjects) {

        public ReadSession {
            allowedProjects = Set.copyOf(allowedProjects);
        }

        /** The allowed project IDs as plain strings (for repositories keyed by {@code String}). */
        public Set<String> allowedProjectValues() {
            return allowedProjects.stream().map(ProjectId::value).collect(Collectors.toUnmodifiableSet());
        }
    }

    private final McpCallerResolver callerResolver;
    private final GrantStateRepository grants;
    private final Clock clock;

    /**
     * Verifies caller identity and requires at least one live {@link Scope#READ} grant on any project.
     *
     * @throws TrustException {@code HOST_ATTESTATION_REQUIRED} / attestation failure or {@code SESSION_NOT_GRANTED}
     */
    public ReadSession openAnyRead(@Nullable String actor) {
        AuthorId author = callerResolver.verify(actor, ToolCall.current(), "");
        Set<ProjectId> allowed = grants.liveReadProjectIds(author, clock.instant());
        if (allowed.isEmpty()) {
            throw notGranted(author, ErrorPhrase.ANY_GRANT.text());
        }
        return new ReadSession(author, allowed);
    }

    /**
     * Verifies caller identity and requires a live {@link Scope#READ} grant on {@code rawProject} BEFORE any project
     * existence lookup so ungranted and nonexistent projects produce identical {@code SESSION_NOT_GRANTED} refusals.
     */
    public ReadSession openProjectRead(@Nullable String actor, @Nullable String rawProject) {
        AuthorId author = callerResolver.verify(actor, ToolCall.current(), "");
        String project = VisibleText.text("project", rawProject, false, true);
        if (project == null) {
            throw ValidationException.invalid("project", ValidationReason.REQUIRED);
        }
        ProjectId projectId = ProjectId.of(project);
        if (!grants.hasLive(author, projectId, Scope.READ, clock.instant())) {
            throw notGranted(author, projectId.value());
        }
        return new ReadSession(author, Set.of(projectId));
    }

    /**
     * Opens a read session for a tool with an optional {@code project} filter: enforces {@link #openProjectRead} when
     * {@code optionalProject} is given, otherwise {@link #openAnyRead}. A project with a control character is given: it is refused
     * and never widens the read to every project.
     */
    public ReadSession openProjectsRead(@Nullable String actor, @Nullable String optionalProject) {
        if (!VisibleText.token(optionalProject).isEmpty()) {
            return openProjectRead(actor, optionalProject);
        }
        return openAnyRead(actor);
    }

    /**
     * All projects on which an already-verified {@code author} currently holds a live {@link Scope#READ} grant.
     * Used after {@link #openProjectRead} to mask cross-project references without hiding projects the caller can read.
     */
    public Set<ProjectId> allowedProjectsOf(AuthorId author) {
        return grants.liveReadProjectIds(author, clock.instant());
    }

    private static TrustException notGranted(AuthorId author, String projectLabel) {
        return new TrustException(TrustCode.SESSION_NOT_GRANTED,
                List.of(author.value(), Scope.READ.token(), projectLabel),
                Map.of("author", List.of(author.value()), "scope", List.of(Scope.READ.token()),
                        "project", List.of(projectLabel)));
    }
}
