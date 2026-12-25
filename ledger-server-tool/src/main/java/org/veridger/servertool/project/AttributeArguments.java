// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.project;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.domain.model.ProjectAttrInput;

/**
 * The attributes of a project on the command line: {@code <name>=<value>[,<value>...]}. The first value of an attribute
 * that keeps one main value is its main value; {@code <name>=} with nothing after it clears the attribute, so its default is in
 * effect again. The ledger checks the names and the values; a text without {@code =} is refused here.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class AttributeArguments {

    static List<ProjectAttrInput> parse(@Nullable List<@Nullable String> texts) {
        List<ProjectAttrInput> inputs = new ArrayList<>();
        if (texts == null) {
            return inputs;
        }
        for (String text : texts) {
            int at = text == null ? -1 : text.indexOf('=');
            if (at <= 0) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
            String name = text.substring(0, at).strip();
            List<String> values = Arrays.stream(text.substring(at + 1).split(",")).map(String::strip)
                    .filter(value -> !value.isEmpty()).toList();
            inputs.add(new ProjectAttrInput(name, values, null));
        }
        return inputs;
    }
}
