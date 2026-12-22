// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolutionException;
import org.junit.jupiter.api.extension.ParameterResolver;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import tools.jackson.databind.json.JsonMapper;

/**
 * Gives a test method of an {@link McpServerTest} class what it works with: a {@link McpSession} (a real client of
 * the running server, closed after the test), a {@link Scenario} (a project of its own), a {@link RawHttp} or a
 * {@link TransferHttp} client, or the {@link SharedSeed} of the application context, which must be unchanged after the test.
 */
@NullMarked
public final class McpExtension implements ParameterResolver, AfterEachCallback {

    private static final ExtensionContext.Namespace NAMESPACE = ExtensionContext.Namespace
            .create(McpExtension.class);

    @Override
    public boolean supportsParameter(ParameterContext parameter, ExtensionContext extension) {
        Class<?> type = parameter.getParameter().getType();
        return type == McpSession.class || type == Scenario.class || type == SharedSeed.class || type == RawHttp.class
                || type == TransferHttp.class;
    }

    @Override
    public Object resolveParameter(ParameterContext parameter, ExtensionContext extension) {
        ApplicationContext context = SpringExtension.getApplicationContext(extension);
        Class<?> type = parameter.getParameter().getType();
        if (type == McpSession.class) {
            // the store closes the session when the test is over
            return extension.getStore(NAMESPACE).computeIfAbsent(new SessionKey(parameter.getIndex(),
                    extension.getUniqueId()), _ -> McpSession.open(context), McpSession.class);
        }
        if (type == Scenario.class) {
            return new Scenario(context);
        }
        if (type == SharedSeed.class) {
            SharedSeeds seeds = context.getBean(SharedSeeds.class);
            extension.getStore(NAMESPACE).put(SharedSeeds.class, seeds);
            return seeds.get();
        }
        if (type == RawHttp.class) {
            return new RawHttp(port(context), context.getBean(JsonMapper.class), Attester.of(context));
        }
        if (type == TransferHttp.class) {
            return new TransferHttp(port(context));
        }
        throw new ParameterResolutionException("unsupported parameter " + type);
    }

    /** Checks the shared seed after a test that was given it. */
    @Override
    public void afterEach(ExtensionContext extension) {
        SharedSeeds seeds = extension.getStore(NAMESPACE).get(SharedSeeds.class, SharedSeeds.class);
        if (seeds != null) {
            seeds.assertUnchanged();
        }
    }

    private static int port(ApplicationContext context) {
        return context.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
    }

    /** The key of a session in the store of one test. */
    private record SessionKey(int index, String test) {
    }
}
