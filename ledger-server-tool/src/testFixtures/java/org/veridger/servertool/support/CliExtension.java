// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.support;

import java.nio.file.Path;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.stream.Stream;
import javax.sql.DataSource;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolver;
import org.springframework.boot.SpringApplication;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.ProcessUser;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.ProgramStart;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.database.driver.DriverLoader;
import org.veridger.database.driver.LedgerJdbcProperties;
import org.veridger.database.driver.RegisteredDriver;
import org.veridger.database.schema.ApplicationAccountAccess;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.servertool.ServerToolApplication;
import org.veridger.servertool.deploy.HostAccounts;
import org.veridger.servertool.owner.OwnerAccountPropertySource;
import org.veridger.servertool.secret.SecretInput;
import org.veridger.servertool.secret.StdinSecretInput;
import org.veridger.testing.database.TestDatabaseScanFilter;
import org.veridger.testing.database.TestDriverRegistration;
import org.veridger.testing.database.TestSchemaServices;

/**
 * JUnit extension that hands a test a {@link Cli} to start the application of the server side ({@link ProgramStart}). Only the input and
 * output boundaries can be swapped.
 *
 * <p>A start costs far more than most commands. A test that checks many lines of one command, or needs other commands to prepare
 * or to read back what it checks, runs one of them with {@link Cli#run} and the rest in an {@link OpenCli}, a program that was
 * started the same way and stays open: {@link Cli#open} for a program with a database or settings of the test, or the parameter
 * {@link OpenCli} for the one program of the test JVM that has neither.
 */
public final class CliExtension implements ParameterResolver {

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

        public Cli() {
            this(null, null, List.of(), null, null, null);
        }

        /** A Cli whose standard input holds these bytes (what a pipe would give {@code --stdin}); without it the input is empty. */
        public Cli withStandardInput(String text) {
            return new Cli(database, processUser, extraArguments, text.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    hostAccounts, applicationAccount);
        }

        /** A Cli whose host commands ({@code prepare-host}) find the accounts of the host in these (a test plays them). */
        public Cli withHostAccounts(HostAccounts accounts) {
            return new Cli(database, processUser, extraArguments, standardInput, accounts, applicationAccount);
        }

        /**
         * A Cli whose application has the PostgreSQL driver registered (so the condition of the product holds by its own path)
         * and leaves the product's DataSource configuration out of its scan (the way the admin web tests do): the ledger beans
         * (the real services, repositories and transaction manager) are created over this database, which the test has
         * built with the real migrator, instead of over the DataSource of the registered driver. The DataSource is handed
         * in without a close method, so it is still open when the run has closed the context and the test reads the rows.
         */
        public Cli withDatabase(DataSource dataSource) {
            return new Cli(dataSource, processUser, extraArguments, standardInput, hostAccounts, applicationAccount);
        }

        /**
         * A Cli whose {@code setup} asks this DataSource, the connections of the application account of the test database
         * (the login of {@code ledger.test.app-user}, every connection using the schema of the test), whether that account
         * can use the schema. In a deployment the check opens its own connection with the registered driver (the owner
         * account of the run is another account); the test brings the application account as it does the database.
         */
        public Cli withApplicationAccount(DataSource application) {
            return new Cli(database, processUser, extraArguments, standardInput, hostAccounts, application);
        }

        /** A Cli that runs as this process user (the account name that the audit trail records as {@code cli:<name>}). */
        public Cli asProcessUser(String name) {
            return new Cli(database, name, extraArguments, standardInput, hostAccounts, applicationAccount);
        }

        /** A Cli that also gets these command line arguments (for example {@code --spring.config.import=...}). */
        public Cli withArguments(String... arguments) {
            List<String> all = new ArrayList<>(extraArguments);
            all.addAll(List.of(arguments));
            return new Cli(database, processUser, List.copyOf(all), standardInput, hostAccounts, applicationAccount);
        }

        /** @param input null keeps the product Console input; @param output null keeps the product stream output */
        public Outcome run(Path secretsDirectory, @Nullable SecretInput input, @Nullable CliOutput output,
                String... args) {
            return ProgramStart.run(new SpringApplication(ServerToolApplication.class), output, setup(input, args), settings(secretsDirectory), args);
        }

        /**
         * Starts the application with a first command line as {@link #run} does, and keeps it open for more lines. The first line
         * has to succeed: what it throws reaches the test.
         */
        public OpenCli open(Path secretsDirectory, @Nullable SecretInput input, CliOutput output, String... args) {
            return OpenCli.start(new SpringApplication(ServerToolApplication.class), output, setup(input, args), settings(secretsDirectory), args);
        }

        /**
         * The same with a first line that has nothing to do with the test and needs no ledger: it asks for a default of the
         * installation. The first line decides whether the program has the beans of the ledger, so the lines that follow must need no
         * ledger either.
         */
        public OpenCli open(Path secretsDirectory) {
            return open(secretsDirectory, null, new RecordingOutput(), "install-default", "instance-name");
        }

        private List<String> settings(Path secretsDirectory) {
            List<String> all = new ArrayList<>(List.of("--ledger.secrets.directory=" + secretsDirectory));
            all.addAll(extraArguments);
            return all;
        }

        /** What the test plays in the application that runs this line. */
        private Consumer<GenericApplicationContext> setup(@Nullable SecretInput input, String... line) {
            boolean stdinFlag = Stream.concat(Stream.of(line), extraArguments.stream()).anyMatch("--stdin"::equals);
            return generic -> {
                if (database != null) {
                    // the test brings its own database: the product's configuration of the DataSource is left out of the
                    // scan, and the registration of the PostgreSQL driver lets the product's own condition hold
                    // (TestDatabaseScanFilter)
                    generic.getEnvironment().getPropertySources()
                            .addLast(new MapPropertySource("testDriver", TestDriverRegistration.settings()));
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
                    ProgramStart.standardInput(shared).accept(generic);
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
            };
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
        return new Cli().open(ProgramStart.folderNeverMade());
    }
}
