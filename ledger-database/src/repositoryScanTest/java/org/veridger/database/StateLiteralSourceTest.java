// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.rule.CheckOutcome;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.OAuthKeyState;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.rule.UploadState;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.domain.workrule.WorkRuleSetKind;
import org.veridger.domain.workrule.WorkRuleSetState;

/**
 * A state or kind column of these repositories takes its values from the enum of the domain: the SQL binds the constant of the enum
 * and never writes its token as a literal, so a renamed or removed constant cannot leave a query that selects nothing.
 */
@VeridgerKind("UNIT")
class StateLiteralSourceTest {

    /** The repository source (under the repository package) and the enums whose tokens its SQL binds. */
    private static final Map<String, List<Class<? extends Enum<?>>>> BOUND = Map.ofEntries(
            Map.entry("OAuthSigningKeyRepository.java", List.of(OAuthKeyState.class)),
            Map.entry("OidcTrustRepository.java", List.of(OidcTrustState.class)),
            Map.entry("WorkRuleReadRepository.java", List.of(WorkRuleSetKind.class, WorkRuleSetState.class)),
            Map.entry("WorkRuleMutationRepository.java", List.of(WorkRuleProposalState.class, WorkRuleSetState.class)),
            Map.entry("MilestoneRepository.java", List.of(MilestoneStatus.class, IssueStatus.class, SpecStatus.class,
                    TaskState.class, CriterionState.class, HistoryEntity.class)),
            Map.entry("MilestoneEvidenceRepository.java", List.of(HistoryEntity.class, HistoryOp.class)),
            Map.entry("TestWaiverRepository.java", List.of(TestWaiverState.class)),
            Map.entry("TestRunRepository.java", List.of(TestRunState.class, TestRunSource.class, TestOutcome.class,
                    TestCaseState.class)),
            Map.entry("TestIngestRepository.java", List.of(TestIngestState.class, TestIngestFormat.class)),
            Map.entry("UploadStagingRepository.java", List.of(UploadState.class)),
            Map.entry("IssueMergeGuardImpl.java", List.of(IssueStatus.class)),
            Map.entry("CaseSequenceImpl.java", List.of(IssueStatus.class)),
            Map.entry("IssueQueryRepository.java", List.of(IssueStatus.class, DeliverableTarget.class)),
            Map.entry("SpecQueryRepository.java", List.of(SpecStatus.class, HistoryEntity.class)),
            Map.entry("TaskQueryRepository.java", List.of(TaskState.class, DeliverableTarget.class)),
            Map.entry("StatsQueryRepository.java", List.of(HistoryEntity.class)),
            Map.entry("CriterionQueryRepository.java", List.of(CriterionState.class, MilestoneStatus.class, HistoryEntity.class,
                    HistoryOp.class)),
            Map.entry("CriterionVersionArchiveRepository.java", List.of(HistoryEntity.class, HistoryOp.class)),
            Map.entry("DeliverableQueryRepository.java", List.of(DeliverableTarget.class, CheckResult.class)),
            Map.entry("VerificationRepository.java", List.of(HistoryEntity.class, HistoryOp.class, CheckOutcome.class,
                    VerificationVerdict.class)),
            Map.entry("VerificationQueryRepository.java", List.of(HistoryEntity.class, HistoryOp.class,
                    VerificationVerdict.class)),
            Map.entry("HistoryQueryRepository.java", List.of(HistoryEntity.class, HistoryOp.class)),
            Map.entry("AttentionSql.java", List.of(IssueStatus.class, SpecStatus.class, TaskState.class, CriterionState.class,
                    MilestoneStatus.class, TestCaseState.class, TestWaiverState.class, TestOutcome.class)));

    /** A comparison of the kind of a milestone item with a literal; the token of a kind is bound (StateParameters). */
    private static final Pattern ITEM_KIND_LITERAL = Pattern.compile("item_kind\\s*(?:=|<>|(?:NOT\\s+)?IN\\s*\\()\\s*'",
            Pattern.CASE_INSENSITIVE);

    private static final Path FOLDER = Path.of("src", "main", "java", "org", "veridger", "database", "repository");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7553")
    @Test
    @DisplayName("the SQL of a repository binds the constants of the enum of a state or kind column and writes none as a literal")
    void stateTokensAreBoundNotWritten() throws IOException {
        List<String> literals = new ArrayList<>();
        for (var entry : BOUND.entrySet()) {
            String text = Files.readString(FOLDER.resolve(entry.getKey()), StandardCharsets.UTF_8);
            for (Class<? extends Enum<?>> type : entry.getValue()) {
                Matcher matcher = literalOf(type).matcher(text);
                while (matcher.find()) {
                    literals.add(entry.getKey() + ": " + matcher.group());
                }
            }
        }
        assertThat(literals).as("state or kind tokens written as SQL literals").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7554")
    @Test
    @DisplayName("no repository compares the kind of a milestone item with a literal")
    void theKindOfAMilestoneItemIsBound() throws IOException {
        List<Path> sources = sources();
        assertThat(sources).isNotEmpty();
        List<String> literals = new ArrayList<>();
        for (Path source : sources) {
            Matcher matcher = ITEM_KIND_LITERAL.matcher(Files.readString(source, StandardCharsets.UTF_8));
            while (matcher.find()) {
                literals.add(source.getFileName() + ": " + matcher.group());
            }
        }
        assertThat(literals).as("kinds of milestone items written as SQL literals").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7555")
    @Test
    @DisplayName("every repository that names a state parameter, or uses a constant or a condition of a class that does, makes its statements with the client that binds them")
    void theStatementsWithStateParametersAreMadeByTheBindingClient() throws IOException {
        Map<String, String> texts = new HashMap<>();
        for (Path source : sources()) {
            String name = source.getFileName().toString().replace(".java", "");
            if (!"StateParameters".equals(name)) {
                texts.put(name, Files.readString(source, StandardCharsets.UTF_8));
            }
        }
        Set<String> users = new TreeSet<>();
        Set<String> found = named(texts, "StateParameters");
        while (users.addAll(found)) {
            found = new TreeSet<>();
            for (String user : users) {
                found.addAll(named(texts, user));
            }
        }
        assertThat(users).contains("AttentionSql", "IssueQueryRepository", "SearchQueryRepository");
        assertThat(users.stream().filter(user -> texts.get(user).contains("private final JdbcClient jdbc;"))
                .filter(user -> !texts.get(user).contains("this.jdbc = StateParameters.binding(jdbc);")))
                .as("repositories whose statements could name a state parameter without a value").isEmpty();
    }

    /** The sources that use a constant, or call a method, of the class {@code owner}. */
    private static Set<String> named(Map<String, String> texts, String owner) {
        Pattern use = Pattern.compile("(?<![\\w.])" + owner + "\\.(?:[A-Z][A-Z_]+\\b|[a-z]\\w*\\()");
        return texts.entrySet().stream().filter(text -> !owner.equals(text.getKey()) && use.matcher(text.getValue()).find())
                .map(Map.Entry::getKey).collect(Collectors.toCollection(TreeSet::new));
    }

    private static List<Path> sources() throws IOException {
        try (Stream<Path> files = Files.list(FOLDER)) {
            return files.filter(file -> file.toString().endsWith(".java")).toList();
        }
    }

    private static Pattern literalOf(Class<? extends Enum<?>> type) {
        return Pattern.compile(Arrays.stream(type.getEnumConstants()).map(Enum::name).map(Pattern::quote)
                .collect(Collectors.joining("|", "'(?:", ")'")));
    }
}
