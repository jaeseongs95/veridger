// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.Rows;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.model.Project;
import org.veridger.domain.value.ProjectId;

/**
 * The one component that pins a project row ({@link ProjectPinner}): NOT_FOUND when the project does not exist,
 * CONCURRENT_MODIFICATION when the version changed for every one of the 16 attempts, and the two users of the pin (the writes,
 * through {@link Rows}, and the grants of the owner, through {@link GrantService}) take it from this component.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class ProjectPinnerTest {

    private static final int ATTEMPTS = 16;

    /** A project repository that reads the given project and answers every pin with "the version moved" except the one numbered {@code succeedOn}. */
    private static ProjectRepository repositoryPinning(Project project, AtomicInteger pins, int succeedOn) {
        return (ProjectRepository) Proxy.newProxyInstance(ProjectRepository.class.getClassLoader(),
                new Class<?>[] {ProjectRepository.class}, (_, method, _) -> {
                    if ("findById".equals(method.getName())) {
                        return Optional.of(project);
                    }
                    if ("pinVersion".equals(method.getName())) {
                        return pins.incrementAndGet() == succeedOn;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static Project project(Scenario s) {
        return s.bean(ProjectRepository.class).findById(ProjectId.of(s.projectId())).orElseThrow();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8512")
    @Test
    @DisplayName("the pin of a project that exists changes nothing in the row, and the pin of a project that does not exist is NOT_FOUND naming the project")
    void theProjectIsPinnedOrNotFound(Scenario s) {
        ProjectPinner pinner = s.bean(ProjectPinner.class);
        Project before = project(s);

        pinner.pin(before.id());

        assertThat(project(s)).as("the pin writes back the version it read").isEqualTo(before);
        LedgerException missing = Expect.failure(() -> pinner.pin(ProjectId.of("no-such-project")),
                LookupCode.NOT_FOUND);
        assertThat(missing.args()).containsExactly("project", "no-such-project");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8513")
    @Test
    @DisplayName("a project whose version changes for every attempt is CONCURRENT_MODIFICATION after 16 attempts, and one that settles at the 16th attempt is pinned")
    void theNumberOfAttemptsIsBounded(Scenario s) {
        Project project = project(s);

        AtomicInteger exhausted = new AtomicInteger();
        ProjectPinner never = new ProjectPinner(repositoryPinning(project, exhausted, -1));
        LedgerException failure = Expect.failure(() -> never.pin(project.id()), ConflictCode.CONCURRENT_MODIFICATION);
        assertThat(exhausted).as("one read and one pin for each of the 16 attempts").hasValue(ATTEMPTS);
        assertThat(failure.args()).containsExactly("project", project.id().value());

        AtomicInteger lastChance = new AtomicInteger();
        new ProjectPinner(repositoryPinning(project, lastChance, ATTEMPTS)).pin(project.id());
        assertThat(lastChance).hasValue(ATTEMPTS);

        AtomicInteger firstTry = new AtomicInteger();
        new ProjectPinner(repositoryPinning(project, firstTry, 1)).pin(project.id());
        assertThat(firstTry).as("the first attempt that holds is the last one").hasValue(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8514")
    @Test
    @DisplayName("the writes (Rows.pinProject) and the grants of the owner (GrantService) pin the project through the one component")
    void theWritesAndTheGrantsUseTheOnePinner(Scenario s) {
        for (Class<?> user : List.of(Rows.class, GrantService.class)) {
            assertThat(Arrays.stream(user.getConstructors()).flatMap(constructor -> Arrays.stream(
                    constructor.getParameterTypes()))).as(user.getSimpleName()).contains(ProjectPinner.class);
        }
        Expect.fails(() -> s.bean(Rows.class).pinProject(ProjectId.of("no-such-project")), LookupCode.NOT_FOUND);
    }
}
