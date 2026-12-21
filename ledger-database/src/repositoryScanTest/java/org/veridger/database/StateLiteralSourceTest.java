// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.OAuthKeyState;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.domain.workrule.WorkRuleSetKind;
import org.veridger.domain.workrule.WorkRuleSetState;

/**
 * A state or kind column of these repositories takes its values from the enum of the domain: the SQL binds the constant of the enum
 * and never writes its token as a literal, so a renamed or removed constant cannot leave a query that selects nothing.
 */
class StateLiteralSourceTest {

    /** The repository source (under the repository package) and the enums whose tokens its SQL binds. */
    private static final Map<String, List<Class<? extends Enum<?>>>> BOUND = Map.of(
            "OAuthSigningKeyRepository.java", List.of(OAuthKeyState.class),
            "OidcTrustRepository.java", List.of(OidcTrustState.class),
            "WorkRuleReadRepository.java", List.of(WorkRuleSetKind.class, WorkRuleSetState.class),
            "WorkRuleMutationRepository.java", List.of(WorkRuleProposalState.class, WorkRuleSetState.class),
            "MilestoneRepository.java", List.of(MilestoneStatus.class),
            "TestWaiverRepository.java", List.of(TestWaiverState.class),
            "AttentionSql.java", List.of(IssueStatus.class, SpecStatus.class, TaskState.class, CriterionState.class,
                    MilestoneStatus.class, TestCaseState.class, TestWaiverState.class, TestOutcome.class));

    @Test
    @DisplayName("the SQL of a repository binds the constants of the enum of a state or kind column and writes none as a literal")
    void stateTokensAreBoundNotWritten() throws IOException {
        Path folder = Path.of("src", "main", "java", "org", "veridger", "database", "repository");
        List<String> literals = new ArrayList<>();
        for (var entry : BOUND.entrySet()) {
            String text = Files.readString(folder.resolve(entry.getKey()), StandardCharsets.UTF_8);
            for (Class<? extends Enum<?>> type : entry.getValue()) {
                Matcher matcher = literalOf(type).matcher(text);
                while (matcher.find()) {
                    literals.add(entry.getKey() + ": " + matcher.group());
                }
            }
        }
        assertThat(literals).as("state or kind tokens written as SQL literals").isEmpty();
    }

    private static Pattern literalOf(Class<? extends Enum<?>> type) {
        return Pattern.compile(Arrays.stream(type.getEnumConstants()).map(Enum::name).map(Pattern::quote)
                .collect(Collectors.joining("|", "'(?:", ")'")));
    }
}
