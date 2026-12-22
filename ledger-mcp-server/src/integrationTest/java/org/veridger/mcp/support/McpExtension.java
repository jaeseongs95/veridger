// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolutionException;
import org.junit.jupiter.api.extension.ParameterResolver;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import tools.jackson.databind.json.JsonMapper;

/**
 * Gives a test method of an {@link McpServerTest} class what it works with: a {@link McpSession} (a real client of
 * the running server, closed after the test), a {@link Scenario} (a project of its own), a {@link RawHttp} client, or the
 * {@link SharedSeed} of the application context, which must be unchanged after the test.
 */
@NullMarked
public final class McpExtension implements ParameterResolver {

    private static final ExtensionContext.Namespace NAMESPACE = ExtensionContext.Namespace
            .create(McpExtension.class);

    @Override
    public boolean supportsParameter(ParameterContext parameter, ExtensionContext extension) {
        Class<?> type = parameter.getParameter().getType();
        return type == McpSession.class || type == Scenario.class || type == SharedSeed.class || type == RawHttp.class;
    }

    @Override
    public Object resolveParameter(ParameterContext parameter, ExtensionContext extension) {
        ApplicationContext context = SpringExtension.getApplicationContext(extension);
        Class<?> type = parameter.getParameter().getType();
        if (type == McpSession.class) {
            return extension.getStore(NAMESPACE).computeIfAbsent(new SessionKey(parameter.getIndex(),
                    extension.getUniqueId()), key -> new ClosingSession(McpSession.open(context)), ClosingSession.class)
                    .session();
        }
        if (type == Scenario.class) {
            return new Scenario(context);
        }
        if (type == SharedSeed.class) {
            SharedSeeds seeds = context.getBean(SharedSeeds.class);
            return extension.getStore(NAMESPACE).computeIfAbsent(SharedSeed.class,
                    key -> new CheckedSeed(seeds.get(), seeds), CheckedSeed.class).seed();
        }
        if (type == RawHttp.class) {
            return new RawHttp(context.getEnvironment().getRequiredProperty("local.server.port", Integer.class),
                    context.getBean(JsonMapper.class), Attester.of(context));
        }
        throw new ParameterResolutionException("unsupported parameter " + type);
    }

    /** The key of a session in the store of one test. */
    private record SessionKey(int index, String test) {
    }

    /** A session that the store closes when the test is over. */
    private record ClosingSession(McpSession session) implements AutoCloseable {

        @Override
        public void close() {
            session.close();
        }
    }

    /** The shared seed of a test, checked by the store when the test is over. */
    private record CheckedSeed(SharedSeed seed, SharedSeeds seeds) implements AutoCloseable {

        @Override
        public void close() {
            seeds.assertUnchanged();
        }
    }
}
