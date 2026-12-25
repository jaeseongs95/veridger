// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.criterion;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.CriterionVersionLinkService;
import org.veridger.application.admin.CriterionVersionLinkService.Entry;
import org.veridger.application.admin.CriterionVersionLinkService.Link;
import org.veridger.application.admin.CriterionVersionLinkService.Status;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.Command;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.database.driver.DriverRegistrar;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;

/**
 * {@code criterion-version-links list|restore|discard}: the 12.x links of a release criterion to a version other than its own
 * milestone, which the upgrade to milestones could not carry.
 *
 * <ul>
 * <li>{@code list} shows each link of the source with the milestone its version became and what it is to the ledger now; it
 *     changes nothing.</li>
 * <li>{@code restore} copies each link that can be restored into the read-only archive of such links, with one row of the
 *     owner's audit trail each. The archive is written by the owner account only, so the command needs
 *     {@code --owner-account} (its password is typed or read with {@code --stdin}, as for {@code migrate}).</li>
 * <li>{@code discard} records each link that is neither restored nor the criterion's own milestone as given up, one row of
 *     the owner's audit trail each, and changes nothing else.</li>
 * </ul>
 *
 * <p>The links are read from the history of the ledger: the links that the upgrade decision {@code keep} recorded, and the
 * 12.x history rows, which can miss links. {@code --dry-run} shows what {@code restore} or {@code discard} would write and
 * writes nothing. A link restored or given up already is left alone, so a second run writes nothing.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class CriterionVersionLinksCommand implements Command {

    static final String PROJECT = "project";
    static final String DRY_RUN = "dry-run";
    static final String OWNER_ACCOUNT = "owner-account";
    static final String STDIN = "stdin";

    private static final Set<String> OPTIONS = Set.of(PROJECT, DRY_RUN, OWNER_ACCOUNT, STDIN);
    private static final String NONE = "-";

    /** What the command does. */
    enum Action {
        LIST, RESTORE, DISCARD
    }

    /** The word of each action on the command line. */
    private static final Map<String, Action> ACTIONS = Map.of("list", Action.LIST, "restore", Action.RESTORE, "discard",
            Action.DISCARD);

    private final ObjectProvider<CliLedger> ledger;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.CRITERION_VERSION_LINKS;
    }

    @Override
    public Set<String> options() {
        return OPTIONS;
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments, CommandCall call) {
        Action action = action(operands);
        String project = CliOptions.valueOrNull(arguments, PROJECT);
        boolean dryRun = CliOptions.flag(arguments, DRY_RUN);
        boolean ownerAccount = CliOptions.value(arguments, OWNER_ACCOUNT).isPresent();
        boolean stdin = CliOptions.flag(arguments, STDIN);
        if (action == Action.LIST && dryRun) {
            // list writes nothing anyway: a dry run of it is a mistake of the command line
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        if (stdin && !ownerAccount) {
            // --stdin gives a password: with no account that asks for one it has no use
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        if (action == Action.RESTORE && !dryRun && !ownerAccount) {
            throw new UsageException(ServerErrorCode.OWNER_ACCOUNT_REQUIRED);
        }
        CliLedger target = DatabaseBeans.require(ledger);
        CriterionVersionLinkService links = target.criterionVersionLinks();
        List<Link> found = target.call(() -> links.historyLinks(project));
        if (found.stream().anyMatch(link -> link.source() == CriterionVersionLinkService.Source.HISTORY)) {
            output.warn(messages.get("criterion-version-links.history-incomplete"));
        }
        List<Entry> entries;
        int written;
        if (action == Action.LIST || dryRun) {
            entries = target.call(() -> links.plan(found));
            written = 0;
        } else if (action == Action.RESTORE) {
            CriterionVersionLinkService.Result result = target.call(() -> links.restore(found, target.actor()));
            entries = result.entries();
            written = result.written();
        } else {
            CriterionVersionLinkService.Result result = target.call(() -> links.discard(found, target.actor()));
            entries = result.entries();
            written = result.written();
        }
        entries.forEach(entry -> output.info(line(action, dryRun, entry)));
        output.info(summary(entries));
        if (action == Action.RESTORE) {
            output.info(messages.get(dryRun ? "criterion-version-links.would-restore" : "criterion-version-links.restored",
                    String.valueOf(dryRun ? entries.stream().filter(Entry::restorable).count() : written)));
        } else if (action == Action.DISCARD) {
            output.info(messages.get(dryRun ? "criterion-version-links.would-discard" : "criterion-version-links.discarded",
                    String.valueOf(dryRun ? entries.stream().filter(Entry::discardable).count() : written)));
        }
    }

    private static Action action(List<String> operands) {
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        if (operands.size() > 1) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        Action action = ACTIONS.get(operands.getFirst());
        if (action == null) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        return action;
    }

    private String line(Action action, boolean dryRun, Entry entry) {
        Link link = entry.link();
        String milestoneId = entry.milestoneId();
        String milestone = milestoneId == null ? messages.get("criterion-version-links.no-milestone")
                : messages.get("criterion-version-links.milestone",
                        entry.milestoneName() == null ? NONE : printable(entry.milestoneName()),
                        printable(milestoneId), messages.get(matchKey(entry.match())));
        String source = messages.get(sourceKey(link.source()))
                + (entry.discarded() ? messages.get("criterion-version-links.given-up") : "");
        String versionId = link.versionId();
        return messages.get("criterion-version-links.line", outcome(action, dryRun, entry), printable(link.projectId()),
                printable(link.criterionId()), printable(link.versionName()),
                versionId == null ? NONE : printable(versionId), milestone, source);
    }

    /** The status of the entry for {@code list}, or what {@code restore} or {@code discard} did (or would do) with it. */
    private String outcome(Action action, boolean dryRun, Entry entry) {
        String status = messages.get(statusKey(entry.status()));
        boolean acted = action == Action.RESTORE ? entry.restorable() : action == Action.DISCARD && entry.discardable();
        if (!acted) {
            return status;
        }
        if (action == Action.RESTORE) {
            return messages.get(dryRun ? "criterion-version-links.would-restore-one"
                    : "criterion-version-links.did-restore");
        }
        return messages.get(dryRun ? "criterion-version-links.would-discard-one"
                : "criterion-version-links.did-discard");
    }

    private static String matchKey(CriterionVersionLinkService.Match match) {
        return switch (match) {
            case ID -> "criterion-version-links.match.ID";
            case NAME -> "criterion-version-links.match.NAME";
            case NONE -> "criterion-version-links.match.NONE";
        };
    }

    private static String sourceKey(CriterionVersionLinkService.Source source) {
        return switch (source) {
            case HISTORY_KEEP -> "criterion-version-links.source.HISTORY_KEEP";
            case HISTORY -> "criterion-version-links.source.HISTORY";
        };
    }

    private static String statusKey(Status status) {
        return switch (status) {
            case NO_CRITERION -> "criterion-version-links.status.NO_CRITERION";
            case RESTORED -> "criterion-version-links.status.RESTORED";
            case NO_MATCH -> "criterion-version-links.status.NO_MATCH";
            case OWN_MILESTONE -> "criterion-version-links.status.OWN_MILESTONE";
            case RESTORABLE -> "criterion-version-links.status.RESTORABLE";
        };
    }

    private String summary(List<Entry> entries) {
        Map<Status, Integer> counts = new EnumMap<>(Status.class);
        for (Status status : Status.values()) {
            counts.put(status, 0);
        }
        entries.forEach(entry -> counts.merge(entry.status(), 1, Integer::sum));
        long givenUp = entries.stream().filter(Entry::discarded).count();
        return messages.get("criterion-version-links.summary", String.valueOf(entries.size()),
                String.valueOf(counts.get(Status.RESTORABLE)), String.valueOf(counts.get(Status.RESTORED)),
                String.valueOf(counts.get(Status.OWN_MILESTONE)), String.valueOf(counts.get(Status.NO_MATCH)),
                String.valueOf(counts.get(Status.NO_CRITERION)), String.valueOf(givenUp));
    }

    /** Text of the data: a control character is shown as ? so that it cannot steer the terminal. */
    private static String printable(String text) {
        return DriverRegistrar.printable(text);
    }
}
