// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import java.util.List;
import java.util.function.BiConsumer;
import org.jspecify.annotations.Nullable;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.WhoamiService;
import org.veridger.domain.rule.Channel;

/**
 * One call of each way through the gate, invoked with a given actor, null for a call without one: a write (every write service takes
 * the one course of a write), a batch, which proves its caller itself, and whoami.
 */
public record WriteCall(String name, BiConsumer<Scenario, @Nullable String> invoke) {

    @Override
    public String toString() {
        return name;
    }

    public static List<WriteCall> all() {
        return List.of(
                new WriteCall("save", (s, actor) -> s.bean(SaveService.class).save(actor,
                        s.create("issue", null, s.issueFields("t")))),
                new WriteCall("batch", (s, actor) -> s.bean(BatchService.class).batch(actor, Scenario.uuid(),
                        List.of(new BatchOpInput.Save("issue", Fields.of(s.issueFields("t")), Scenario.REASON, null,
                                null)))),
                new WriteCall("whoami", (s, actor) -> s.bean(WhoamiService.class).whoami(actor, Channel.AUTHOR)));
    }
}
