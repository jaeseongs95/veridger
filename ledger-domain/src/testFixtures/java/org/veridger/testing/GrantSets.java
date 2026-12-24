// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The permissions that a test grants together for the whole work on one kind of record, under the name of the kind. A test
 * that is about one permission names that permission: any other name stands for itself.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class GrantSets {

    /** The scope tokens that {@code names} stand for, in the order given. */
    public static List<String> tokens(String... names) {
        return Arrays.stream(names).flatMap(GrantSets::expand).distinct().toList();
    }

    private static Stream<String> expand(String name) {
        return switch (name) {
            case "issue" -> Stream.of("issue_create", "issue_update", "milestone_create", "milestone_update");
            case "spec" -> Stream.of("spec_create", "spec_update", "adr_create", "adr_update");
            case "task" -> Stream.of("task_create", "task_update", "criterion_create", "criterion_update");
            case "deliverable" -> Stream.of("deliverable_create", "deliverable_update", "verification_record");
            default -> Stream.of(name);
        };
    }
}
