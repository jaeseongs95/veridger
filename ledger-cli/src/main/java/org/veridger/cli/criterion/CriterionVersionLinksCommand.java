// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.criterion;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.CriterionVersionLinkService;
import org.veridger.application.admin.CriterionVersionLinkService.Entry;
import org.veridger.application.admin.CriterionVersionLinkService.Link;
import org.veridger.application.admin.CriterionVersionLinkService.Status;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOptions;
import org.veridger.cli.CliOutput;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.UsageException;
import org.veridger.cli.database.CliLedger;
import org.veridger.cli.database.DatabaseBeans;
import org.veridger.cli.secret.SecretInput;
import org.veridger.cli.secret.StandardInput;
import org.veridger.cli.secret.StdinSecretInput;
import org.veridger.database.driver.DriverRegistrar;
import org.veridger.database.driver.RegisteredDriver;
import org.veridger.database.repository.CriterionVersionArchiveRepository.SourceKind;
import org.veridger.database.repository.CriterionVersionBackupRepository;
import org.veridger.domain.error.InfrastructureException;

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
 * <p>The source is the history of the ledger ({@code --source=history}, the default: the links that the upgrade decision
 * {@code keep} recorded, and the 12.x history rows, which can miss links) or a copy of the database from before the upgrade
 * ({@code --source=backup --backup-url=<jdbc-url> --backup-account=<account> [--backup-schema=<schema>]}), read over one
 * read-only connection. The password of the backup account is typed with hidden input, or with {@code --stdin} read from the
 * next line of standard input (after the line of the owner account when {@code --owner-account} is given too); it is used for
 * the connection only and never stored. A URL that holds a password is refused before any command runs, as every option
 * of that kind is ({@code CliRunner}), so no secret is on the command line. {@code --dry-run} shows what {@code restore} or {@code discard} would write and writes nothing. A link restored
 * or given up already is left alone, so a second run writes nothing.
 */
@Component
public class CriterionVersionLinksCommand implements Command {

    static final String PROJECT = "project";
    static final String SOURCE = "source";
    static final String BACKUP_URL = "backup-url";
    static final String BACKUP_ACCOUNT = "backup-account";
    static final String BACKUP_SCHEMA = "backup-schema";
    static final String DRY_RUN = "dry-run";
    static final String OWNER_ACCOUNT = "owner-account";
    static final String STDIN = "stdin";

    private static final Set<String> OPTIONS = Set.of(PROJECT, SOURCE, BACKUP_URL, BACKUP_ACCOUNT, BACKUP_SCHEMA, DRY_RUN,
            OWNER_ACCOUNT, STDIN);
    /** The schema name rule of the ledger setting {@code ledger.schema.name}: no other text becomes an identifier. */
    private static final Pattern SCHEMA = Pattern.compile("[a-z][a-z0-9_]{0,29}");
    private static final String NONE = "-";

    /** What the command does. */
    enum Action {
        LIST, RESTORE, DISCARD
    }

    /** The word of each action on the command line. */
    private static final Map<String, Action> ACTIONS = Map.of("list", Action.LIST, "restore", Action.RESTORE, "discard",
            Action.DISCARD);
    private static final String HISTORY_SOURCE = "history";
    /** The word of each source on the command line, and whether it is the copy of the database. */
    private static final Map<String, Boolean> SOURCES = Map.of(HISTORY_SOURCE, false, "backup", true);

    private final ObjectProvider<CliLedger> ledger;
    private final SecretInput input;
    private final StandardInput standardInput;
    private final CliOutput output;
    private final CliMessages messages;

    CriterionVersionLinksCommand(ObjectProvider<CliLedger> ledger, SecretInput input, StandardInput standardInput,
            CliOutput output, CliMessages messages) {
        this.ledger = ledger;
        this.input = input;
        this.standardInput = standardInput;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.CRITERION_VERSION_LINKS;
    }

    @Override
    public Set<String> options() {
        return OPTIONS;
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        Action action = action(operands);
        String project = CliOptions.valueOrNull(arguments, PROJECT);
        boolean backup = backupSource(arguments);
        boolean dryRun = CliOptions.flag(arguments, DRY_RUN);
        boolean ownerAccount = CliOptions.value(arguments, OWNER_ACCOUNT).isPresent();
        boolean stdin = CliOptions.flag(arguments, STDIN);
        if (action == Action.LIST && dryRun) {
            // list writes nothing anyway: a dry run of it is a mistake of the command line
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        if (stdin && !backup && !ownerAccount) {
            // --stdin gives a password: with no account that asks for one it has no use
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        if (action == Action.RESTORE && !dryRun && !ownerAccount) {
            throw new UsageException(ErrorCode.OWNER_ACCOUNT_REQUIRED);
        }
        BackupOptions backupOptions = backup ? backupOptions(arguments) : null;
        CliLedger target = DatabaseBeans.require(ledger);
        CriterionVersionLinkService links = target.criterionVersionLinks();
        List<Link> found = backupOptions == null ? target.call(() -> links.historyLinks(project))
                : readBackup(target, links, backupOptions, project, stdin);
        if (!backup && found.stream().anyMatch(link -> link.source() == SourceKind.HISTORY)) {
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

    /** Whether the source is a copy of the database; the backup options are refused with the history source. */
    private static boolean backupSource(ApplicationArguments arguments) {
        Boolean backup = SOURCES.get(CliOptions.value(arguments, SOURCE).orElse(HISTORY_SOURCE));
        if (backup == null) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        boolean backupOptions = arguments.containsOption(BACKUP_URL) || arguments.containsOption(BACKUP_ACCOUNT)
                || arguments.containsOption(BACKUP_SCHEMA);
        if (!backup && backupOptions) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        return backup;
    }

    private record BackupOptions(String url, String account, String schema) {
    }

    private static BackupOptions backupOptions(ApplicationArguments arguments) {
        String url = CliOptions.required(arguments, BACKUP_URL);
        String account = CliOptions.required(arguments, BACKUP_ACCOUNT);
        String schema = CliOptions.valueOrNull(arguments, BACKUP_SCHEMA);
        if (schema != null && !SCHEMA.matcher(schema).matches()) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        return new BackupOptions(url, account, schema);
    }

    private List<Link> readBackup(CliLedger target, CriterionVersionLinkService links, BackupOptions options,
            String project, boolean stdin) {
        String schema = options.schema() != null ? options.schema() : target.schemaName();
        // made here, not injected: the source is chosen per command line (the flag), as for secret-set
        SecretInput source = stdin ? new StdinSecretInput(standardInput.stream()) : input;
        char[] password = source.read(messages.get("criterion-version-links.backup-prompt", options.account()));
        try {
            if (password == null || password.length == 0) {
                throw new FailureException(ErrorCode.EMPTY_SECRET);
            }
            CriterionVersionBackupRepository.Access access =
                    new CriterionVersionBackupRepository.Access(options.url(), options.account(), password, schema);
            CriterionVersionLinkService.BackupLinks read = target.call(() -> {
                try {
                    return links.backupLinks(access, project);
                } catch (InfrastructureException unreadable) {
                    // the copy, not the ledger, failed: the reason names the URL without a password and the kind of the
                    // failure; the cause is in the log
                    throw new FailureException(ErrorCode.BACKUP_UNREADABLE, unreadable,
                            RegisteredDriver.sanitize(options.url()), unreadable.getMessage());
                }
            });
            if (!read.beforeUpgrade()) {
                throw new FailureException(ErrorCode.BACKUP_AFTER_UPGRADE, String.valueOf(read.schemaVersion()));
            }
            return read.links();
        } finally {
            if (password != null) {
                Arrays.fill(password, '\0');
            }
        }
    }

    private String line(Action action, boolean dryRun, Entry entry) {
        Link link = entry.link();
        String milestone = entry.milestoneId() == null ? messages.get("criterion-version-links.no-milestone")
                : messages.get("criterion-version-links.milestone", printable(entry.milestoneName()),
                        printable(entry.milestoneId()), messages.get("criterion-version-links.match." + entry.match()));
        String source = messages.get("criterion-version-links.source." + link.source())
                + (entry.discarded() ? messages.get("criterion-version-links.given-up") : "");
        return messages.get("criterion-version-links.line", outcome(action, dryRun, entry), printable(link.projectId()),
                printable(link.criterionId()), printable(link.versionName()),
                link.versionId() == null ? NONE : printable(link.versionId()), milestone, source);
    }

    /** The status of the entry for {@code list}, or what {@code restore} or {@code discard} did (or would do) with it. */
    private String outcome(Action action, boolean dryRun, Entry entry) {
        String status = messages.get("criterion-version-links.status." + entry.status());
        boolean acted = action == Action.RESTORE ? entry.restorable() : action == Action.DISCARD && entry.discardable();
        if (!acted) {
            return status;
        }
        String verb = action == Action.RESTORE ? "restore" : "discard";
        return messages.get("criterion-version-links." + (dryRun ? "would-" + verb + "-one" : "did-" + verb));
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
