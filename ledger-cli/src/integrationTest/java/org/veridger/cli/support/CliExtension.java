// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

import javax.sql.DataSource;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolver;
import org.veridger.cli.CliException;
import org.veridger.cli.CliFailureAnalyzer;
import org.veridger.cli.CliOutput;
import org.veridger.cli.CliRunner;
import org.veridger.cli.ErrorKey;
import org.veridger.cli.LedgerCliApplication;
import org.veridger.cli.deploy.HostAccounts;
import org.veridger.cli.owner.OwnerAccountPropertySource;
import org.veridger.cli.secret.ProcessUser;
import org.veridger.cli.secret.SecretInput;
import org.veridger.cli.secret.StandardInput;
import org.veridger.cli.secret.StdinSecretInput;
import org.veridger.database.driver.DriverLoader;
import org.veridger.database.driver.LedgerJdbcProperties;
import org.veridger.database.driver.RegisteredDriver;
import org.veridger.database.schema.ApplicationAccountAccess;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.testing.database.TestDatabaseScanFilter;
import org.veridger.testing.database.TestDriverRegistration;
import org.veridger.testing.database.TestSchemaServices;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.ExitCodeEvent;
import org.springframework.boot.ExitCodeExceptionMapper;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * JUnit extension that hands a test a {@link Cli} to start the real application the way {@code main} does. Only the input and
 * output boundaries can be swapped. The exit code is the one Boot publishes as an {@link ExitCodeEvent} after
 * {@code CliExitCodeMapper} mapped the failure, or the code of {@link SpringApplication#exit} when the run succeeded; the failure
 * report itself is what Boot logs ({@code CliFailureAnalyzer}), which a test reads with {@code OutputCaptureExtension}.
 *
 * <p>A start costs far more than most commands. A test that checks many lines of one command, or needs other commands to prepare
 * or to read back what it checks, runs one of them with {@link Cli#run} and the rest in an {@link OpenCli}, a program that was
 * started the same way and stays open: {@link Cli#open} for a program with a database or settings of the test, or the parameter
 * {@link OpenCli} for the one program of the test JVM that has neither.
 */
public final class CliExtension implements ParameterResolver {

    /** @param failure what {@code SpringApplication.run} threw, or null; @param context closed by the time the run returns */
    public record Outcome(int exitCode, @Nullable RuntimeException failure,
            @Nullable ConfigurableApplicationContext context) {

        /** The refusal in the failure chain, if the run was refused. */
        public Optional<CliException> refusal() {
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause instanceof CliException refusal) {
                    return Optional.of(refusal);
                }
            }
            return Optional.empty();
        }

        /** The error code of the refusal in the failure chain, if the run was refused. */
        public Optional<ErrorKey> code() {
            return refusal().map(CliException::code);
        }
    }

    /** The name the test application account is shown under in the refusal (the tests read it back from the message arguments). */
    public static final String APPLICATION_ACCOUNT_NAME = "test_app_account";

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class Cli {

        private final @Nullable DataSource database;
        private final @Nullable String processUser;
        private final List<String> extraArguments;
        private final byte @Nullable [] standardInput;
        private final @Nullable HostAccounts hostAccounts;
        private final @Nullable DataSource applicationAccount;
        private final java.util.Map<String, String> environmentVariables;
        private final Consumer<GenericApplicationContext> beans;

        Cli() {
            this(null, null, List.of(), null, null, null, java.util.Map.of(), _ -> {
            });
        }

        /** A Cli whose standard input holds these bytes (what a pipe would give {@code --stdin}); without it the input is empty. */
        public Cli withStandardInput(String text) {
            return new Cli(database, processUser, extraArguments, text.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    hostAccounts, applicationAccount, environmentVariables, beans);
        }

        /** A Cli whose host commands ({@code prepare-host}) find the accounts of the host in these (a test plays them). */
        public Cli withHostAccounts(HostAccounts accounts) {
            return new Cli(database, processUser, extraArguments, standardInput, accounts, applicationAccount,
                    environmentVariables, beans);
        }

        /**
         * A Cli whose application has the PostgreSQL driver registered (so the condition of the product holds by its own path)
         * and leaves the product's DataSource configuration out of its scan (the way the admin web tests do): the ledger beans
         * (the real services, repositories and transaction manager) are created over this database, which the test has
         * built with the real migrator, instead of over the DataSource of the registered driver. The DataSource is handed
         * in without a close method, so it is still open when the run has closed the context and the test reads the rows.
         */
        public Cli withDatabase(DataSource dataSource) {
            return new Cli(dataSource, processUser, extraArguments, standardInput, hostAccounts, applicationAccount,
                    environmentVariables, beans);
        }

        /**
         * A Cli whose {@code setup} asks this DataSource, the connections of the application account of the test database
         * (the login of {@code ledger.test.app-user}, every connection using the schema of the test), whether that account
         * can use the schema. In a deployment the check opens its own connection with the registered driver (the owner
         * account of the run is another account); the test brings the application account as it does the database.
         */
        public Cli withApplicationAccount(DataSource application) {
            return new Cli(database, processUser, extraArguments, standardInput, hostAccounts, application,
                    environmentVariables, beans);
        }

        /** A Cli that runs as this process user (the account name that the audit trail records as {@code cli:<name>}). */
        public Cli asProcessUser(String name) {
            return new Cli(database, name, extraArguments, standardInput, hostAccounts, applicationAccount,
                    environmentVariables, beans);
        }

        /** A Cli that also gets these command line arguments (for example {@code --spring.config.import=...}). */
        public Cli withArguments(String... arguments) {
            List<String> all = new ArrayList<>(extraArguments);
            all.addAll(List.of(arguments));
            return new Cli(database, processUser, List.copyOf(all), standardInput, hostAccounts, applicationAccount,
                    environmentVariables, beans);
        }

        /** A Cli whose Spring Environment contains these simulated environment variables without passing them on argv. */
        public Cli withEnvironment(java.util.Map<String, String> variables) {
            java.util.Map<String, String> merged = new java.util.LinkedHashMap<>(environmentVariables);
            merged.putAll(variables);
            return new Cli(database, processUser, extraArguments, standardInput, hostAccounts, applicationAccount,
                    java.util.Map.copyOf(merged), beans);
        }

        /** A Cli whose application also gets the beans that this registers (a seam of the product that a test plays). */
        public Cli withBeans(Consumer<GenericApplicationContext> registration) {
            return new Cli(database, processUser, extraArguments, standardInput, hostAccounts, applicationAccount,
                    environmentVariables, beans.andThen(registration));
        }

        /** @param input null keeps the product Console input; @param output null keeps the product stream output */
        public Outcome run(Path secretsDirectory, @Nullable SecretInput input, @Nullable CliOutput output,
                String... args) {
            AtomicReference<@Nullable ConfigurableApplicationContext> started = new AtomicReference<>();
            ExitCodes exitCodes = new ExitCodes();
            try {
                ConfigurableApplicationContext context = start(secretsDirectory, input, output, started, exitCodes, args);
                return new Outcome(SpringApplication.exit(context), null, context);
            } catch (RuntimeException failure) {
                // The test entry plays the CLI boundary (what main() does): whatever the start throws is handed to the
                // test in the Outcome, which asserts on it. Nothing is swallowed.
                return new Outcome(exitCodes.code.get(), failure, started.get());
            }
        }

        /**
         * Starts the application with a first command line as {@link #run} does, and keeps it open for more lines. The first line
         * has to succeed: what it throws reaches the test.
         */
        public OpenCli open(Path secretsDirectory, @Nullable SecretInput input, CliOutput output, String... args) {
            OpenCli.requireNoStartOfItsOwn(args);
            SwitchedOutput switched = new SwitchedOutput(output);
            return new OpenCli(start(secretsDirectory, input, switched, new AtomicReference<>(), new ExitCodes(), args), switched);
        }

        /**
         * The same with a first line that has nothing to do with the test and needs no ledger: it measures an empty file. The first
         * line decides whether the program has the beans of the ledger, so the lines that follow must need no ledger either.
         */
        public OpenCli open(Path secretsDirectory) {
            try {
                Path file = Files.createTempFile("open-cli-", ".txt");
                try {
                    return open(secretsDirectory, null, _ -> {
                    }, "attachments-prepare", file.toString());
                } finally {
                    Files.delete(file);
                }
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        private ConfigurableApplicationContext start(Path secretsDirectory, @Nullable SecretInput input,
                @Nullable CliOutput output, AtomicReference<@Nullable ConfigurableApplicationContext> started,
                ExitCodes exitCodes, String... args) {
            List<String> all = new ArrayList<>(List.of(args));
            all.add("--ledger.secrets.directory=" + secretsDirectory);
            all.addAll(extraArguments);
            boolean stdinFlag = all.contains("--stdin");
            SpringApplicationBuilder builder = new SpringApplicationBuilder(LedgerCliApplication.class)
                    .listeners(exitCodes)
                    .initializers(ctx -> {
                        started.set(ctx);
                        GenericApplicationContext generic = (GenericApplicationContext) ctx;
                        if (!environmentVariables.isEmpty()) {
                            generic.getEnvironment().getPropertySources().addFirst(
                                    new org.springframework.core.env.MapPropertySource("testEnvironment",
                                            new java.util.LinkedHashMap<>(environmentVariables)));
                        }
                        if (database != null) {
                            generic.getBeanFactory().registerSingleton("testDatabaseScanFilter", new TestDatabaseScanFilter());
                        }
                        if (database != null) {
                            // the ledger data source is the primary one, as in production
                            generic.registerBean("testDataSource", DataSource.class, () -> new DelegatingDataSource(database),
                                    bd -> bd.setPrimary(true));
                            // the scan filter also leaves out the product's registeredDriver bean, which a read of a backup
                            // copy connects with; the test hands the context the registered test driver in its place, loaded
                            // by the product's loader from the product's settings (as that bean does) on first use and
                            // closed with the context
                            generic.registerBean("testRegisteredDriver", RegisteredDriver.class,
                                    () -> generic.getBean(DriverLoader.class)
                                            .load(generic.getBean(LedgerJdbcProperties.class).driver()),
                                    bd -> {
                                        bd.setLazyInit(true);
                                        bd.setDestroyMethodName("close");
                                    });
                        }
                        if (applicationAccount != null) {
                            generic.registerBean("testApplicationAccountAccess", ApplicationAccountAccess.class,
                                    () -> new ApplicationAccountAccess(APPLICATION_ACCOUNT_NAME,
                                            TestSchemaServices.verifier(applicationAccount,
                                                    generic.getBean(SchemaProperties.class))));
                        }
                        if (processUser != null) {
                            UserPrincipal principal = () -> processUser;
                            generic.registerBean("testProcessUser", ProcessUser.class, () -> _ -> principal,
                                    bd -> bd.setPrimary(true));
                        }
                        if (standardInput != null) {
                            // one stream for the whole run, as the standard input of a process is: the password of the owner
                            // account (--owner-account with --stdin, read while the settings bind) takes its first line, and a
                            // command that reads a secret too takes the next one
                            java.io.InputStream shared = new java.io.ByteArrayInputStream(standardInput);
                            generic.registerBean("testStandardInput", StandardInput.class,
                                    () -> new StandardInput() {
                                        @Override
                                        public java.io.InputStream stream() {
                                            return shared;
                                        }
                                    }, bd -> bd.setPrimary(true));
                            var sources = generic.getEnvironment().getPropertySources();
                            if (sources.get(OwnerAccountPropertySource.SOURCE_NAME) instanceof OwnerAccountPropertySource owner
                                    && stdinFlag) {
                                // the product reads the process's own standard input there; the test plays it with the stream
                                sources.replace(OwnerAccountPropertySource.SOURCE_NAME, new OwnerAccountPropertySource(
                                        Objects.requireNonNull((String) owner.getProperty("ledger.jdbc.username")), "",
                                        new StdinSecretInput(shared)));
                            }
                        }
                        if (hostAccounts != null) {
                            generic.registerBean("testHostAccounts", HostAccounts.class, () -> hostAccounts,
                                    bd -> bd.setPrimary(true));
                        }
                        if (input != null) {
                            generic.registerBean("testSecretInput", SecretInput.class, () -> input, bd -> bd.setPrimary(true));
                        }
                        if (output != null) {
                            generic.registerBean("testCliOutput", CliOutput.class, () -> output, bd -> bd.setPrimary(true));
                        }
                        beans.accept(generic);
                    });
            if (database != null) {
                // the test brings its own database: the product's configuration of the DataSource is left out of the scan, and
                // the registration of the PostgreSQL driver lets the product's own condition hold (TestDatabaseScanFilter)
                builder.properties(TestDriverRegistration.settings());
            }
            return builder.run(all.toArray(String[]::new));
        }
    }

    /**
     * A program that was started with a first command line and stays open ({@link Cli#open}): each further line is handed to the
     * runner of the product, as Boot hands it the line of a start, and its failure is mapped to the exit code by the mapper of the
     * product. The beans of a command keep nothing from one line to the next. What a line does not do is start: a line with a Spring
     * property ({@code --ledger...}), with {@code --owner-account} or with {@code --stdin} needs a start of its own and is refused
     * here, and the report of a refusal is not printed ({@link #report} gives its text).
     */
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class OpenCli implements AutoCloseable {

        private static final List<String> OPTIONS_OF_A_START = List.of("owner-account", "stdin");

        private final ConfigurableApplicationContext context;
        private final SwitchedOutput output;
        /** One line at a time: the program has one output. */
        private final ReentrantLock line = new ReentrantLock();

        private static DefaultApplicationArguments requireNoStartOfItsOwn(String... args) {
            DefaultApplicationArguments arguments = new DefaultApplicationArguments(args);
            for (String option : arguments.getOptionNames()) {
                if (option.contains(".") || OPTIONS_OF_A_START.contains(option)) {
                    throw new IllegalArgumentException("--" + option + " is read by the start of the program: use Cli.run");
                }
            }
            return arguments;
        }

        /** Runs one more command line; what it prints goes to {@code target}. The outcome has no context: this one stays open. */
        public Outcome run(CliOutput target, String... args) {
            DefaultApplicationArguments arguments = requireNoStartOfItsOwn(args);
            line.lock();
            try {
                output.target = target;
                context.getBean(CliRunner.class).run(arguments);
                return new Outcome(0, null, null);
            } catch (RuntimeException failure) {
                // as in Cli.run: the test asserts on the failure
                return new Outcome(context.getBean(ExitCodeExceptionMapper.class).getExitCode(failure), failure, null);
            } finally {
                line.unlock();
            }
        }

        /** The report that Boot prints for the refusal of a line: its description and, for a usage error, the usage text. */
        public String report(Outcome refused) {
            FailureAnalysis analysis = Objects.requireNonNull(new CliFailureAnalyzer(context.getBeanFactory())
                    .analyze(Objects.requireNonNull(refused.failure(), "the line was not refused")), "the failure is no refusal");
            return analysis.getDescription() + "\n" + Objects.requireNonNullElse(analysis.getAction(), "");
        }

        @Override
        public void close() {
            context.close();
        }
    }

    /** The output of an open program: that of the line that runs now. */
    private static final class SwitchedOutput implements CliOutput {

        private volatile CliOutput target;

        private SwitchedOutput(CliOutput first) {
            this.target = first;
        }

        @Override
        public void info(String text) {
            target.info(text);
        }

        @Override
        public void warn(String text) {
            target.warn(text);
        }
    }

    private static final class ExitCodes implements ApplicationListener<ExitCodeEvent> {

        private final AtomicInteger code = new AtomicInteger();

        @Override
        public void onApplicationEvent(ExitCodeEvent event) {
            code.set(event.getExitCode());
        }
    }

    private static final ExtensionContext.Namespace NAMESPACE = ExtensionContext.Namespace.create(CliExtension.class);

    @Override
    public boolean supportsParameter(ParameterContext parameter, ExtensionContext extension) {
        return List.of(Cli.class, OpenCli.class).contains(parameter.getParameter().getType());
    }

    /**
     * A {@link Cli}, or the {@link OpenCli} without a database and without settings, one for the test JVM: it is started when the
     * first test asks for it and closed when the last test has run.
     */
    @Override
    public Object resolveParameter(ParameterContext parameter, ExtensionContext extension) {
        if (parameter.getParameter().getType() == Cli.class) {
            return new Cli();
        }
        return extension.getRoot().getStore(NAMESPACE).computeIfAbsent(OpenCli.class, _ -> withoutADatabase(), OpenCli.class);
    }

    private static OpenCli withoutADatabase() {
        return new Cli().open(folderNeverMade());
    }

    /** The secrets directory of an open program none of whose lines reads or stores a secret: a name that no folder has. */
    public static Path folderNeverMade() {
        return Path.of(System.getProperty("java.io.tmpdir"), "open-cli-" + UUID.randomUUID());
    }
}
