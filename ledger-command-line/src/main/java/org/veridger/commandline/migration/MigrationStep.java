// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline.migration;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.shell.core.command.CommandContext;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;

/**
 * The steps of {@code tests-migrate}, each one the first operand of the command. The steps that read and change the sources run
 * where the sources are, on a computer that has no ledger database, and the others where the ledger database is.
 */
@RequiredArgsConstructor
public enum MigrationStep {
    EXPORT("export", true, Set.of(MigrationStep.PROJECT, MigrationStep.OUT)),
    PLAN("plan", false, Set.of(MigrationStep.ROOT, MigrationStep.OUT, MigrationStep.CASES, MigrationStep.KIND, MigrationStep.JS_SDK,
            MigrationStep.LANG, MigrationStep.EXCLUDE)),
    RENUMBER("renumber", true, Set.of(MigrationStep.OUT)),
    APPLY("apply", false, Set.of(MigrationStep.ROOT));

    public static final String PROJECT = "project";
    public static final String OUT = "out";
    public static final String CASES = "cases";
    public static final String KIND = "kind";
    public static final String JS_SDK = "js-sdk";
    private static final String ROOT = "root";
    private static final String LANG = "lang";
    private static final String EXCLUDE = "exclude";

    private final String word;
    /** Whether the step works on the ledger database, so the server side runs it. */
    @Getter
    private final boolean usesDatabase;
    private final Set<String> options;

    /** The step that a word of the command line names. */
    public static Optional<MigrationStep> parse(String word) {
        for (MigrationStep step : values()) {
            if (Objects.equals(step.word, word)) {
                return Optional.of(step);
            }
        }
        return Optional.empty();
    }

    /** The options of every step, which are the ones that the command declares on both sides. */
    public static Set<String> allOptions() {
        return Stream.of(values()).flatMap(step -> step.options.stream()).collect(Collectors.toUnmodifiableSet());
    }

    /**
     * The step that the operands name, with no option of another step.
     *
     * @throws UsageException without a step, for a word that is none, and for an option of another step
     */
    public static MigrationStep of(List<String> operands, CommandContext context) {
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        MigrationStep step = parse(operands.getFirst()).orElseThrow(() -> new UsageException(ErrorCode.INVALID_OPTION_VALUE));
        if (allOptions().stream().anyMatch(option -> !step.options.contains(option) && CliOptions.given(context, option))) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        return step;
    }
}
