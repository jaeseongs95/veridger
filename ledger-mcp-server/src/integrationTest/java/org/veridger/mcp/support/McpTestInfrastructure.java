// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NullMarked;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.concurrent.SimpleAsyncTaskScheduler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.testing.TestOwners;

/**
 * What the MCP tests add to the server under test: the database ({@link McpTestDatabase}), the defect categories of
 * an installation that has been set up (one active, one retired) and the seed that the tests which write nothing share.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import(McpTestDatabase.class)
public class McpTestInfrastructure {

    /** Present once the categories are in the database. */
    public record CategoriesSeeded() {
    }

    /**
     * An HTTP route that fails the way a defect fails (MCC-PRN-01): behind the same security as {@code /mcp}, so the
     * request needs the bearer token. The text of its exception must never reach a client.
     */
    @RestController
    public static class FailingRoute {

        /** The path of the route. */
        public static final String PATH = "/probe/boom";

        @GetMapping(PATH)
        String boom() {
            throw new IllegalStateException(ProbeTools.SECRET_DETAIL);
        }
    }

    /**
     * Stops the scheduler of the server (the poll of the code revision) when the context starts to close, and cancels a poll in
     * progress, so that no poll still runs when the copied database is dropped with the beans of the context
     * ({@code ClonedDatabaseConfiguration}): a poll on the dropped database finds no table and logs an error that is no failure of
     * the product (the log of a failed poll is the behavior that the product has, SchedulingErrorConfiguration). The scheduler's
     * own handling of the event only stops new runs and lets a running poll go on. The scheduler is the virtual-thread
     * {@link SimpleAsyncTaskScheduler} that Spring Boot declares because the server's {@code application.yml} enables
     * {@code spring.threads.virtual.enabled}.
     */
    @Order(Ordered.HIGHEST_PRECEDENCE)
    @NullMarked
    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    public static class SchedulerStoppedFirst implements ApplicationListener<ContextClosedEvent> {

        private final SimpleAsyncTaskScheduler scheduler;

        @Override
        public void onApplicationEvent(ContextClosedEvent event) {
            scheduler.close();
        }
    }

    @Bean
    SchedulerStoppedFirst schedulerStoppedFirst(SimpleAsyncTaskScheduler scheduler) {
        return new SchedulerStoppedFirst(scheduler);
    }

    @Bean
    CategoriesSeeded categoriesSeeded(CommonCodeService codes) {
        codes.set(new CodeCommand("ISSUE_CATEGORY", "ARC", "구조", "Architecture", null, null, 1, "ACTIVE"), TestOwners.OWNER);
        codes.set(new CodeCommand("ISSUE_CATEGORY", "RETIRED", "폐기", "Retired", null, null, 9, "INACTIVE"), TestOwners.OWNER);
        return new CategoriesSeeded();
    }

    /** The key source of the OIDC verifier: no test fetches the keys of an issuer over the network. */
    @Bean
    @Primary
    StubOidcKeys stubOidcKeys() {
        return new StubOidcKeys();
    }

    @Bean
    SharedSeeds sharedSeeds(ApplicationContext context) {
        return new SharedSeeds(context);
    }
}
