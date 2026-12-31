// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import org.springframework.stereotype.Component;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.dataformat.yaml.YAMLMapper;
import tools.jackson.dataformat.yaml.YAMLWriteFeature;

/**
 * The YAML of the registration file: kebab-case keys, no line splitting. A component of its own type, not a {@code YAMLMapper}
 * bean: that would be a second {@code ObjectMapper} beside the JSON mapper of Spring Boot.
 */
@Component
public final class RegistrationYaml {

    private final YAMLMapper mapper = YAMLMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.KEBAB_CASE)
            .disable(YAMLWriteFeature.SPLIT_LINES).build();

    YAMLMapper mapper() {
        return mapper;
    }
}
