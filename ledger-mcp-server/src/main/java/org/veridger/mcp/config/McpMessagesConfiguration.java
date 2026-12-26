// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import java.util.Locale;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.MessageSourceAccessor;
import org.veridger.domain.rule.Deprecations;
import org.veridger.mcp.catalog.DescriptionVersions;

/**
 * Every text the MCP server shows to a model (error messages, tool and argument descriptions) comes from the
 * message bundles and is English: the audience is a model, so the text does not follow the caller's language.
 */
@Configuration(proxyBeanMethods = false)
public class McpMessagesConfiguration {

    /** The language of all model-facing text. */
    private static final Locale MODEL_LANGUAGE = Locale.ENGLISH;

    /**
     * A {@code @Bean} method because {@link MessageSourceAccessor} is a Spring class that is given the one language of the
     * model-facing text here; the container would make it with the language of each request.
     */
    @Bean
    MessageSourceAccessor modelMessages(MessageSource messageSource) {
        return new MessageSourceAccessor(messageSource, MODEL_LANGUAGE);
    }

    /** A {@code @Bean} method because the version of the server and the deprecations of the product are values, not beans. */
    @Bean
    DescriptionVersions descriptionVersions(McpServerProperties server, MessageSourceAccessor modelMessages) {
        return new DescriptionVersions(server.getVersion(), Deprecations.PRODUCT, modelMessages);
    }
}
