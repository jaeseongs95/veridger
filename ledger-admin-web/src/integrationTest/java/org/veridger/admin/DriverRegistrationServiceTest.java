// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import org.veridger.database.driver.RegistrationYaml;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.io.Serial;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.Bean;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.setup.DriverRegistrationService;
import org.veridger.testing.DirectoryLinks;
import org.veridger.admin.support.TestDriverJar;
import org.veridger.application.admin.DriverAuditService;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.database.driver.DriverLoader;
import org.veridger.database.driver.DriverRegistrar;
import org.veridger.database.driver.DriverRegistration;
import org.veridger.database.driver.DriverRegistrationFile;
import org.veridger.database.driver.EmbeddedDatabaseRefusal;
import org.veridger.database.driver.LedgerJdbcProperties;
import org.veridger.database.repository.DriverAuditKeyRepository;
import org.veridger.database.repository.OwnerAuditRepository;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.testing.OwnerOnlyFiles;
import org.veridger.testing.TestOwners;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * DRV-005, DRV-016, DRV-020 and ADM-060, ADM-061, ADM-062 as far as the admin does them: the URL the driver must
 * accept, a registration that replaces the file, and the one allowed directory of the driver jars with one unified
 * refusal. The service is made by Spring from its beans (an {@link ApplicationContextRunner}), the way the application
 * makes it.
 */
@VeridgerKind("INT")
class DriverRegistrationServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-05T10:00:00Z"), ZoneOffset.UTC);

    /** The one text the client gets for every refused jar or class (ADM-060). */
    private static final String REFUSED = "the jar or the class cannot be used for a driver";

    /** What a test does with the service. */
    private interface Body {
        void accept(DriverRegistrationService service) throws Exception;
    }

    /** The registered paths are real paths (symbolic links resolved), so the tests compare with real paths. */
    private static Path realDirectory(Path directory, String name) throws IOException {
        return OwnerOnlyFiles.restrict(Files.createDirectories(directory.toRealPath().resolve(name))).toRealPath();
    }

    /** A copy of the PostgreSQL driver jar (the one that the build resolved) as postgresql.jar in {@code directory}, as its real path. */
    private static Path driverJarIn(Path directory) throws IOException {
        String name = "postgresql.jar";
        return OwnerOnlyFiles.copy(TestDriverJar.jar(), directory.resolve(name)).toRealPath();
    }

    private static DriverRegistration register(DriverRegistrationService service, String jar, String className) {
        return service.register(jar, className, TestOwners.OWNER);
    }

    private static LedgerAdminProperties adminProperties(Path registrationFile, Path driverDirectory) {
        Map<String, String> source = Map.of("ledger.admin.driver-file", registrationFile.toString(),
                "ledger.admin.driver-directory", driverDirectory.toString());
        return new Binder(new MapConfigurationPropertySource(source)).bind("ledger.admin",
                Bindable.of(LedgerAdminProperties.class)).get();
    }

    /** The beans the service needs in setup mode (no audit writer, no transaction manager). */
    private static ApplicationContextRunner runner(Path registrationFile, Path driverDirectory, String url) {
        return new ApplicationContextRunner()
                .withBean(DriverRegistrationFile.class,
                        () -> new DriverRegistrationFile(new DriverRegistrationFile.Location(registrationFile), new RegistrationYaml()))
                .withBean(LedgerJdbcProperties.class, () -> new LedgerJdbcProperties(url, "", "", 1,
                        new DriverRegistration(null, null, null, null), 30_000L, 600_000L, 0L, null))
                .withBean(Clock.class, () -> CLOCK)
                .withBean(LedgerAdminProperties.class, () -> adminProperties(registrationFile, driverDirectory))
                .withBean(DriverLoader.class)
                .withUserConfiguration(Registrar.class)
                .withBean(DriverRegistrationService.class);
    }

    /** The driver checks on the URL and the driver folder of the settings, as the configuration of the application makes them. */
    @Configuration(proxyBeanMethods = false)
    static class Registrar {

        @Bean
        DriverRegistrar driverRegistrar(DriverLoader loader, LedgerJdbcProperties jdbc, LedgerAdminProperties admin) {
            return new DriverRegistrar(loader, jdbc.url(), admin.driverDirectory());
        }
    }

    private static void withService(Path registrationFile, Path driverDirectory, String url, Body body) {
        runner(registrationFile, driverDirectory, url)
                .run(context -> body.accept(context.getBean(DriverRegistrationService.class)));
    }

    /** What the application's configuration does for its services: {@code @Transactional} is applied to the beans. */
    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class DeclaredTransactions {
    }

    /**
     * The service of a console: with the audit service of its database (a real {@link DriverAuditService}, whose
     * {@code @Transactional} methods run on the transaction manager of the test, around the writer of the audit row).
     */
    private static void withAuditedService(Path registrationFile, Path driverDirectory, OwnerAuditWriter writer,
            PlatformTransactionManager transactions, Body body) {
        runner(registrationFile, driverDirectory, TestDriverJar.url())
                .withUserConfiguration(DeclaredTransactions.class)
                .withBean(DriverAuditService.class, () -> new DriverAuditService(writer, mock(OwnerAuditRepository.class),
                        mock(DriverAuditKeyRepository.class)))
                .withBean(PlatformTransactionManager.class, () -> transactions)
                .run(context -> body.accept(context.getBean(DriverRegistrationService.class)));
    }

    /**
     * A transaction manager that does what Spring's does around a commit (it runs the synchronizations after the
     * commit and after the completion) with nothing behind it: {@code commit} is what the test says it is.
     */
    @RequiredArgsConstructor
    private static final class CommitOf extends AbstractPlatformTransactionManager {

        @Serial
        private static final long serialVersionUID = 1L;

        private final transient Runnable atCommit;

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            // nothing to begin: there is no database
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            atCommit.run();
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            // nothing to roll back
        }
    }

    /** The files of a directory by name, to see that no temporary file is left. */
    private static List<String> names(Path directory) throws IOException {
        try (var entries = Files.list(directory)) {
            return entries.map(entry -> entry.getFileName().toString()).sorted().toList();
        }
    }

    /** The refusal every unusable jar or class gets: DRIVER_INVALID with the one fixed text and nothing else. */
    private static void assertRefused(Throwable thrown, Path... mustNotAppear) {
        assertThat(thrown).isInstanceOfSatisfying(InfrastructureException.class, e -> {
            assertThat(e.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
            assertThat(e.args()).isEqualTo(List.of(REFUSED));
            assertThat(e.getCause()).as("no cause that a handler could print").isNull();
            for (Path path : mustNotAppear) {
                assertThat(e.getMessage()).doesNotContain(path.toString());
            }
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7631")
    @Test
    @DisplayName("DRV-005: a driver that does not accept the configured JDBC URL is DRIVER_INVALID with the unified text, "
            + "without the password, and nothing is stored")
    void theDriverMustAcceptTheUrl(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("jdbc-driver.yaml");
        Path jar = driverJarIn(realDirectory(directory, "drivers"));

        withService(file, jar.getParent(), "jdbc:example://db.example/ledger?password=secret-value",
                service -> assertThatThrownBy(() -> register(service, jar.toString(), TestDriverJar.DRIVER_CLASS))
                        .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                            assertThat(e.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
                            assertThat(e.args()).isEqualTo(List.of(REFUSED));
                            assertThat(e.args().toString()).doesNotContain("secret-value");
                        }));
        assertThat(file).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7632")
    @Test
    @DisplayName("SET-033: the registration the driver form calls is refused while the JDBC URL of the ledger database is an H2 "
            + "URL (the PostgreSQL jar and class are usable): DRIVER_INVALID with the reason that the ledger database is a "
            + "database system that the operator installs, no registration file")
    void anH2UrlIsRefused(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("jdbc-driver.yaml");
        Path jar = driverJarIn(realDirectory(directory, "drivers"));

        withService(file, jar.getParent(), "jdbc:h2:mem:not-the-ledger",
                service -> assertThatThrownBy(() -> register(service, jar.toString(), TestDriverJar.DRIVER_CLASS))
                        .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                            assertThat(e.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
                            assertThat(e.args()).containsExactly(EmbeddedDatabaseRefusal.REASON);
                        }));
        assertThat(file).as("nothing is registered").doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7633")
    @Test
    @DisplayName("DRV-016/DRV-020: a second registration replaces the first atomically; no temporary file is left")
    void aSecondRegistrationReplacesTheFirst(@TempDir Path directory) throws Exception {
        Path configuration = realDirectory(directory, "config");
        Path file = configuration.resolve("jdbc-driver.yaml");
        Path jar = driverJarIn(realDirectory(directory, "drivers"));

        withService(file, jar.getParent(), TestDriverJar.url(), service -> {
            register(service, jar.toString(), TestDriverJar.DRIVER_CLASS);
            String first = Files.readString(file);
            DriverRegistration second = register(service, jar.toString(), TestDriverJar.DRIVER_CLASS);

            assertThat(Files.readString(file)).isEqualTo(first).contains("registered-at: \"2026-11-05T10:00:00Z\"");
            assertThat(second.registeredAt()).isEqualTo(Instant.parse("2026-11-05T10:00:00Z"));
        });
        try (var entries = Files.list(configuration)) {
            assertThat(entries.toList()).containsExactly(file);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7634")
    @Test
    @DisplayName("DRV-016: the state tells that a restart is needed while the registered driver differs from the one in use")
    void restartIsNeededUntilTheDriverInUseIsTheRegisteredOne(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("jdbc-driver.yaml");
        Path jar = driverJarIn(realDirectory(directory, "drivers"));

        withService(file, jar.getParent(), TestDriverJar.url(), service -> {
            assertThat(service.state().registered()).isInstanceOf(DriverRegistrationService.Registration.None.class);
            assertThat(service.state().restartRequired()).isFalse();
            register(service, jar.toString(), TestDriverJar.DRIVER_CLASS);

            assertThat(service.state().registered()).isInstanceOf(DriverRegistrationService.Registration.Present.class);
            assertThat(service.state().restartRequired()).isTrue();
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7635")
    @Test
    @DisplayName("ADM-060: a jar inside the allowed directory is registered, with its real path")
    void adm060_aJarInsideTheAllowedDirectoryIsRegistered(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("jdbc-driver.yaml");
        Path drivers = realDirectory(directory, "drivers");
        Path jar = driverJarIn(OwnerOnlyFiles.restrict(Files.createDirectories(drivers.resolve("vendor"))));

        withService(file, drivers, TestDriverJar.url(), service -> {
            DriverRegistration registration = register(service, jar.toString(), TestDriverJar.DRIVER_CLASS);

            assertThat(registration.jar()).isEqualTo(jar);
            assertThat(file).exists();
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7636")
    @Test
    @DisplayName("ADM-060: a jar outside the allowed directory is refused with the unified text and nothing is stored")
    void adm060_aJarOutsideTheAllowedDirectoryIsRefused(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("jdbc-driver.yaml");
        Path drivers = realDirectory(directory, "drivers");
        Path outside = driverJarIn(realDirectory(directory, "outside"));

        withService(file, drivers, TestDriverJar.url(), service -> assertRefused(
                catchThrowable(() -> register(service, outside.toString(),
                        TestDriverJar.DRIVER_CLASS)), outside, drivers));
        assertThat(file).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7637")
    @Test
    @DisplayName("ADM-060: a sibling directory whose name starts with the allowed name is outside")
    void adm060_aSiblingWithTheSamePrefixIsOutside(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("jdbc-driver.yaml");
        Path drivers = realDirectory(directory, "drivers");
        Path sibling = driverJarIn(realDirectory(directory, "drivers-evil"));

        withService(file, drivers, TestDriverJar.url(), service -> assertRefused(
                catchThrowable(() -> register(service, sibling.toString(),
                        TestDriverJar.DRIVER_CLASS)), sibling));
        assertThat(file).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7638")
    @Test
    @DisplayName("ADM-060: a path with '..' that leaves the allowed directory is refused")
    void adm060_dotDotThatLeavesTheDirectoryIsRefused(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("jdbc-driver.yaml");
        Path drivers = realDirectory(directory, "drivers");
        driverJarIn(realDirectory(directory, "outside"));
        Path escaping = drivers.resolve("..").resolve("outside").resolve("postgresql.jar");

        withService(file, drivers, TestDriverJar.url(), service -> assertRefused(
                catchThrowable(() -> register(service, escaping.toString(),
                        TestDriverJar.DRIVER_CLASS))));
        assertThat(file).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7639")
    @Test
    @DisplayName("ADM-060: a symbolic link or directory junction in the allowed directory that points outside is refused")
    void adm060_aSymbolicLinkThatPointsOutsideIsRefused(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("jdbc-driver.yaml");
        Path drivers = realDirectory(directory, "drivers");
        Path outsideDir = realDirectory(directory, "outside");
        Path outside = driverJarIn(outsideDir);
        Path linkedSubdir = drivers.resolve("linked-outside");
        DirectoryLinks.createDirectoryLink(linkedSubdir, outsideDir);
        try {
            Path escapedThroughDirLink = linkedSubdir.resolve("postgresql.jar");
            withService(file, drivers, TestDriverJar.url(), service -> assertRefused(
                    catchThrowable(() -> register(service, escapedThroughDirLink.toString(),
                            TestDriverJar.DRIVER_CLASS)), outside));
            assertThat(file).doesNotExist();
        } finally {
            Files.deleteIfExists(linkedSubdir);
        }
        if (directory.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Path fileLink = Files.createSymbolicLink(drivers.resolve("link.jar"), outside);
            withService(file, drivers, TestDriverJar.url(), service -> assertRefused(
                    catchThrowable(() -> register(service, fileLink.toString(),
                            TestDriverJar.DRIVER_CLASS)), outside));
            assertThat(file).doesNotExist();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7640")
    @Test
    @DisplayName("ADM-060: a missing allowed directory refuses every registration with the unified text")
    void adm060_aMissingAllowedDirectoryIsRefused(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("jdbc-driver.yaml");
        Path jar = driverJarIn(realDirectory(directory, "elsewhere"));
        Path missing = directory.toRealPath().resolve("no-such-directory");

        withService(file, missing, TestDriverJar.url(), service -> assertRefused(
                catchThrowable(() -> register(service, jar.toString(),
                        TestDriverJar.DRIVER_CLASS)), missing));
        assertThat(file).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7641")
    @Test
    @DisplayName("ADM-060: a jar that does not exist, a directory and a relative path are refused with the same text")
    void adm060_aMissingJarADirectoryAndARelativePathAreRefused(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("jdbc-driver.yaml");
        Path drivers = realDirectory(directory, "drivers");
        Path missing = drivers.resolve("no-such.jar");
        Path subdirectory = Files.createDirectories(drivers.resolve("a-directory.jar"));

        withService(file, drivers, TestDriverJar.url(), service -> {
            assertRefused(catchThrowable(() -> register(service, missing.toString(),
                    TestDriverJar.DRIVER_CLASS)), missing);
            assertRefused(catchThrowable(() -> register(service, 
                    subdirectory.toString(), TestDriverJar.DRIVER_CLASS)), subdirectory);
            assertRefused(catchThrowable(() -> register(service, "postgresql.jar",
                    TestDriverJar.DRIVER_CLASS)));
        });
        assertThat(file).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7642")
    @Test
    @DisplayName("ADM-060: a jar that cannot be read is refused with the same text (POSIX mode 000 or Windows DENY READ_DATA ACL)")
    void adm060_anUnreadableJarIsRefused(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("jdbc-driver.yaml");
        Path drivers = realDirectory(directory, "drivers");
        Path jar = driverJarIn(drivers);
        Set<String> views = directory.getFileSystem().supportedFileAttributeViews();
        boolean posix = views.contains("posix");
        assumeTrue(posix || views.contains("acl"), "needs POSIX or ACL file permissions");
        Set<PosixFilePermission> savedPosix = posix ? Files.getPosixFilePermissions(jar) : Set.of();
        // the ACL view is there when the file system names it (FileSystem#supportedFileAttributeViews)
        AclFileAttributeView acl = Files.getFileAttributeView(jar, AclFileAttributeView.class);
        List<AclEntry> savedAcl = posix ? List.of() : List.copyOf(acl.getAcl());
        if (posix) {
            Files.setPosixFilePermissions(jar, PosixFilePermissions.fromString("---------"));
        } else {
            List<AclEntry> denied = new ArrayList<>();
            denied.add(AclEntry.newBuilder().setType(AclEntryType.DENY).setPrincipal(acl.getOwner())
                    .setPermissions(AclEntryPermission.READ_DATA).build());
            denied.addAll(savedAcl);
            acl.setAcl(denied);
        }
        try {
            assumeFalse(Files.isReadable(jar), "the process can read the file anyway (a privileged user)");

            withService(file, drivers, TestDriverJar.url(), service -> assertRefused(
                    catchThrowable(() -> register(service, jar.toString(),
                            TestDriverJar.DRIVER_CLASS)), jar));
            assertThat(file).doesNotExist();
        } finally {
            if (posix) {
                Files.setPosixFilePermissions(jar, savedPosix);
            } else {
                acl.setAcl(savedAcl);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7643")
    @Test
    @DisplayName("ADM-060: whatever the loader refuses inside the allowed directory has the same text: not an archive, "
            + "class absent, class that is not a driver")
    void adm060_loaderFailuresHaveTheSameText(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("jdbc-driver.yaml");
        Path drivers = realDirectory(directory, "drivers");
        Path jar = driverJarIn(drivers);
        Path notAnArchive = OwnerOnlyFiles.write(drivers.resolve("text.jar"),
                    "this is text, not an archive".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        withService(file, drivers, TestDriverJar.url(), service -> {
            assertRefused(catchThrowable(() -> register(service, 
                    notAnArchive.toString(), TestDriverJar.DRIVER_CLASS)), notAnArchive);
            assertRefused(catchThrowable(() -> register(service, jar.toString(),
                    "org.example.NoSuchDriver")), jar);
            assertRefused(catchThrowable(() -> register(service, jar.toString(),
                    TestDriverJar.NOT_A_DRIVER_CLASS)), jar);
        });
        assertThat(file).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7644")
    @Test
    @DisplayName("ADM-060: a blank jar and a blank class keep their own messages (they are what the user typed)")
    void adm060_blankFieldsKeepTheirMessages(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("jdbc-driver.yaml");
        Path drivers = realDirectory(directory, "drivers");

        withService(file, drivers, TestDriverJar.url(), service -> {
            assertThatThrownBy(() -> register(service, "  ", TestDriverJar.DRIVER_CLASS))
                    .isInstanceOfSatisfying(InfrastructureException.class, e -> assertThat(e.args())
                            .isEqualTo(List.of("the jar path is missing")));
            assertThatThrownBy(() -> register(service, "/some/where.jar", " "))
                    .isInstanceOfSatisfying(InfrastructureException.class, e -> assertThat(e.args())
                            .isEqualTo(List.of("the driver class name is missing")));
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7645")
    @Test
    @DisplayName("ADM-061: a jar path with ${ is refused with the unified text and nothing is stored")
    void adm061_aPathWithAPlaceholderIsRefused(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("jdbc-driver.yaml");
        Path drivers = realDirectory(directory, "drivers");
        Path jar = driverJarIn(OwnerOnlyFiles.restrict(Files.createDirectories(drivers.resolve("${x}"))));

        withService(file, drivers, TestDriverJar.url(), service -> assertRefused(
                catchThrowable(() -> register(service, jar.toString(),
                        TestDriverJar.DRIVER_CLASS)), jar));
        assertThat(file).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7646")
    @Test
    @DisplayName("ADM-PRN-01: a commit that is refused leaves the registration file byte for byte as it was, no temporary "
            + "file, and the caller gets the failure; with no file before, none exists afterwards")
    void admPrn01_aRefusedCommitLeavesTheFileAlone(@TempDir Path directory) throws Exception {
        Path configuration = realDirectory(directory, "config");
        Path file = configuration.resolve("jdbc-driver.yaml");
        Path jar = driverJarIn(realDirectory(directory, "drivers"));
        OwnerAuditWriter writer = mock(OwnerAuditWriter.class);
        PlatformTransactionManager refusing = new CommitOf(() -> {
            throw new TransactionSystemException("the commit is refused");
        });

        String before = "the registration that was there before\n";
        Files.writeString(file, before);
        withAuditedService(file, jar.getParent(), writer, refusing, service -> assertThatThrownBy(
                () -> register(service, jar.toString(), TestDriverJar.DRIVER_CLASS))
                .isInstanceOf(TransactionSystemException.class));

        verify(writer).record(eq(TestOwners.OWNER), eq(OwnerAction.DRIVER_REGISTERED), eq(TestDriverJar.DRIVER_CLASS),
                anyString());
        assertThat(Files.readString(file)).isEqualTo(before);
        assertThat(names(configuration)).containsExactly("jdbc-driver.yaml");

        Path fresh = configuration.resolve("fresh").resolve("jdbc-driver.yaml");
        withAuditedService(fresh, jar.getParent(), writer, refusing, service -> assertThatThrownBy(
                () -> register(service, jar.toString(), TestDriverJar.DRIVER_CLASS))
                .isInstanceOf(TransactionSystemException.class));
        assertThat(fresh).doesNotExist();
        assertThat(names(fresh.getParent())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7647")
    @Test
    @DisplayName("ADM-PRN-03: the new file is written before the transaction and moved after its commit: at the commit the "
            + "registration file is still the old one, afterwards the new one")
    void admPrn03_theFileIsReplacedAfterTheCommit(@TempDir Path directory) throws Exception {
        Path configuration = realDirectory(directory, "config");
        Path file = configuration.resolve("jdbc-driver.yaml");
        Path jar = driverJarIn(realDirectory(directory, "drivers"));
        String old = "the registration that was there before\n";
        Files.writeString(file, old);
        List<String> seenAtTheRow = new java.util.ArrayList<>();
        List<String> seenAtTheCommit = new java.util.ArrayList<>();
        OwnerAuditWriter writer = mock(OwnerAuditWriter.class);
        doAnswer(_ -> {
            seenAtTheRow.addAll(names(configuration));
            return null;
        }).when(writer).record(any(), any(), any(), any());
        PlatformTransactionManager committing = new CommitOf(() -> {
            try {
                seenAtTheCommit.add(Files.readString(file));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });

        withAuditedService(file, jar.getParent(), writer, committing, service -> register(service, jar.toString(),
                TestDriverJar.DRIVER_CLASS));

        assertThat(seenAtTheRow).as("the new file already exists when the audit row is written").hasSize(2)
                .contains("jdbc-driver.yaml");
        assertThat(seenAtTheCommit).containsExactly(old);
        assertThat(Files.readString(file)).contains("registered-at: \"2026-11-05T10:00:00Z\"");
        assertThat(names(configuration)).containsExactly("jdbc-driver.yaml");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7648")
    @Test
    @DisplayName("ADM-PRN-02 (service): a replacement that fails after the commit is an error to the caller, the audit row "
            + "was written and committed (it records the attempt), the file is as it was, no temporary file is left")
    void admPrn02_aFailedMoveAfterTheCommitIsAnError(@TempDir Path directory) throws Exception {
        Path configuration = realDirectory(directory, "config");
        // a registration file that cannot be replaced: the name is a directory that is not empty
        Path file = Files.createDirectories(configuration.resolve("jdbc-driver.yaml"));
        Files.writeString(file.resolve("occupied"), "x");
        Path jar = driverJarIn(realDirectory(directory, "drivers"));
        OwnerAuditWriter writer = mock(OwnerAuditWriter.class);
        List<String> events = new java.util.ArrayList<>();
        PlatformTransactionManager committing = new CommitOf(() -> events.add("commit"));

        withAuditedService(file, jar.getParent(), writer, committing, service -> assertThatThrownBy(
                () -> register(service, jar.toString(), TestDriverJar.DRIVER_CLASS))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.INTERNAL_ERROR)));

        verify(writer).record(eq(TestOwners.OWNER), eq(OwnerAction.DRIVER_REGISTERED), eq(TestDriverJar.DRIVER_CLASS),
                anyString());
        assertThat(events).as("the transaction committed before the move failed").containsExactly("commit");
        assertThat(names(configuration)).containsExactly("jdbc-driver.yaml");
        assertThat(names(file)).containsExactly("occupied");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7649")
    @Test
    @DisplayName("ADM-PRN-04: in setup mode (no audit writer, no transaction manager) the file is replaced at once")
    void admPrn04_setupModeReplacesTheFileAtOnce(@TempDir Path directory) throws Exception {
        Path configuration = realDirectory(directory, "config");
        Path file = configuration.resolve("jdbc-driver.yaml");
        Path jar = driverJarIn(realDirectory(directory, "drivers"));

        withService(file, jar.getParent(), TestDriverJar.url(), service -> {
            register(service, jar.toString(), TestDriverJar.DRIVER_CLASS);
            assertThat(Files.readString(file)).contains("postgresql.jar").contains(TestDriverJar.DRIVER_CLASS);
        });
        assertThat(names(configuration)).containsExactly("jdbc-driver.yaml");
    }
}
