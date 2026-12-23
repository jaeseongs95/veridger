// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.opentest4j.TestAbortedException;
import org.veridger.database.driver.DriverDataSources;
import org.veridger.database.driver.DriverLoader;
import org.veridger.database.driver.DriverLoaders;
import org.veridger.database.driver.DriverRegistration;
import org.veridger.database.driver.LedgerDataSourceConfiguration;
import org.veridger.database.driver.LedgerJdbcProperties;
import org.veridger.database.driver.RegisteredDriver;
import org.veridger.database.fake.BaseFakeDriver;
import org.veridger.database.fake.FakeDriverA;
import org.veridger.database.fake.FakeDriverB;
import org.veridger.database.fake.NoDefaultConstructorDriver;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.Databases;
import org.veridger.testing.database.PostgresDriver;
import org.veridger.testing.database.TestDatabaseSettings;
import org.veridger.testing.database.TestSchemaServices;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.BroadAccess;
import org.veridger.testing.OwnerOnlyFiles;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.source.ConfigurationProperty;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** DRV-002 to DRV-009, DRV-011, DRV-012, DRV-017 to DRV-019, DRV-021, DRV-025 to DRV-027, DRV-029, DCP-01: the driver boundary and its
 * registration (DRV-028, the owner refusal, is NOT_RUN: it needs a file of another owner). */
@VeridgerKind("INT")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(LedgerDatabaseExtension.class)
class DriverBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-11-05T10:00:00Z");
    /** The loader is a stateless component with no dependency, so the tests make it the way the Spring context does. */
    private static final DriverLoader LOADER = new DriverLoader();

    private @Nullable Path fakeJar;

    private Path fakeJar() {
        return Objects.requireNonNull(fakeJar, "fakeJar");
    }

    @TempDir
    Path temp;

    @BeforeAll
    void buildTheFakeJar(@TempDir Path shared) throws IOException {
        OwnerOnlyFiles.restrict(shared);
        Path jarPath = shared.resolve("fake-drivers.jar");
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(jarPath))) {
            for (Class<?> type : List.of(BaseFakeDriver.class, FakeDriverA.class, FakeDriverB.class,
                    NoDefaultConstructorDriver.class)) {
                String entry = type.getName().replace('.', '/') + ".class";
                jar.putNextEntry(new JarEntry(entry));
                try (var in = Objects.requireNonNull(
                        DriverBoundaryTest.class.getClassLoader().getResourceAsStream(entry), entry)) {
                    jar.write(in.readAllBytes());
                }
                jar.closeEntry();
            }
        }
        OwnerOnlyFiles.restrict(jarPath);
        fakeJar = jarPath;
    }

    @BeforeEach
    void trustTheTempDirectory() {
        OwnerOnlyFiles.restrict(temp);
    }

    private static Path locationOf(Class<?> type) {
        try {
            return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The sample driver jar of the tests: a copy of the PostgreSQL driver jar of the build (its path is the system property
     * {@code ledger.test.postgres-jar}) in a directory of its own that only its owner can use (the loader refuses a jar, or
     * a directory, that other accounts can write, and the Gradle cache is not that on every file system).
     */
    private static final Path DRIVER_JAR = OwnerOnlyFiles.copyToNewDirectory(PostgresDriver.jar());

    private static String sha(Path file) {
        try {
            return Sha256.ofBytes(Files.readAllBytes(file)).hex();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static ErrorCode codeOf(Throwable thrown) {
        return ((InfrastructureException) thrown).code();
    }

    private static InfrastructureException describing(Path jar, String className, String url) {
        return catchThrowableOfType(InfrastructureException.class,
                () -> LOADER.describe(jar, className, url, NOW));
    }

    static Stream<Path> unusableJarPaths() {
        Path tmp = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath();
        return Stream.of(Path.of("relative.jar"), tmp, tmp.resolve("no-such-driver.jar"),
                tmp.resolve("sub").resolve("..").resolve("x.jar"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0420")
    @ParameterizedTest
    @MethodSource("unusableJarPaths")
    void drv002_aPathThatIsNotAUsableJarIsRefused(Path path) {
        assertThat(codeOf(describing(path, PostgresDriver.CLASS_NAME, "jdbc:postgresql://127.0.0.1:1/x"))).isEqualTo(
                InfrastructureCode.DRIVER_INVALID);
    }

    /** A file that is called a jar and is not one. */
    private record Broken(String name, byte[] content) {
        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<Broken> brokenArchives() throws IOException {
        byte[] real = Files.readAllBytes(DRIVER_JAR);
        return Stream.of(new Broken("text file", "this is not an archive".getBytes(StandardCharsets.UTF_8)),
                new Broken("empty file", new byte[0]),
                new Broken("truncated jar", java.util.Arrays.copyOf(real, 100)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1097")
    @ParameterizedTest
    @MethodSource("brokenArchives")
    void drv003_aFileThatIsNotAJarIsRefused(Broken broken) {
        Path file = OwnerOnlyFiles.write(temp.resolve("broken.jar"), broken.content());
        assertThat(codeOf(describing(file, PostgresDriver.CLASS_NAME, "jdbc:postgresql://127.0.0.1:1/x"))).isEqualTo(
                InfrastructureCode.DRIVER_INVALID);
    }

    /** A class name and the part of the reason that tells it apart. */
    private record ClassProblem(String className, String reason) {
    }

    static Stream<ClassProblem> classProblems() {
        return Stream.of(new ClassProblem("org.veridger.database.fake.Missing", "is not in"),
                new ClassProblem("java.lang.String", "does not implement java.sql.Driver"),
                new ClassProblem(NoDefaultConstructorDriver.class.getName(), "no public no-argument constructor"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1098")
    @ParameterizedTest
    @MethodSource("classProblems")
    void drv004_aClassThatIsNotAUsableDriverIsRefusedWithItsOwnReason(ClassProblem problem) {
        InfrastructureException thrown = describing(fakeJar(), problem.className(), "jdbc:fake:x");
        assertThat(thrown.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
        assertThat(thrown.args().getFirst()).contains(problem.reason());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0405")
    @Test
    void drv005_aDriverThatDoesNotAcceptTheUrlIsRefusedAndThePasswordIsNotShown() {
        InfrastructureException thrown = describing(DRIVER_JAR, PostgresDriver.CLASS_NAME,
                "jdbc:other://localhost/db?user=a&password=top-secret");
        assertThat(thrown.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
        assertThat(thrown.args().getFirst()).doesNotContain("top-secret").contains("***");
    }

    private static Set<String> registeredDrivers() {
        return Collections.list(DriverManager.getDrivers()).stream().map(d -> d.getClass().getName())
                .collect(Collectors.toSet());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0418")
    @DisplayName("DRV-006 / DRV-007 / TXD-013: the chain is class loader driver simple data source hikari and the driver manager is not used")
    @Test
    void drv006_007_011_theChainIsClassLoaderDriverSimpleDataSourceHikariAndTheDriverManagerIsNotUsed(
            Databases databases) throws SQLException {
        // the real chain on the PostgreSQL of the test PC, in a schema of its own (the product's ledger.schema.name)
        TestDatabaseSettings settings = databases.database().settings();
        String url = settings.url();
        String schema = databases.reserveSchemaName();
        Path jar = DRIVER_JAR;
        Set<String> before = registeredDrivers();
        DriverRegistration registration = LOADER.describe(jar, PostgresDriver.CLASS_NAME, url, NOW);
        assertThat(registration).isEqualTo(new DriverRegistration(jar, PostgresDriver.CLASS_NAME, sha(jar), NOW));
        LedgerJdbcProperties properties = new LedgerJdbcProperties(url, settings.user(),
                settings.ownerPassword().orElse(null), 2, registration);
        try (RegisteredDriver registered = LOADER.load(registration);
                HikariDataSource pool = DriverDataSources.create(registered, properties, schema)) {
            Driver driver = registered.driver();
            assertThat(registeredDrivers()).as("the DriverManager is not involved while the pool runs").isEqualTo(before);
            assertThat(driver.getClass().getClassLoader()).isInstanceOf(URLClassLoader.class);
            assertThat(pool.getDataSource()).isInstanceOf(SimpleDriverDataSource.class);
            try (Connection c = pool.getConnection(); var s = c.createStatement(); var rs = s.executeQuery("SELECT 1")) {
                assertThat(rs.next()).isTrue();
            }
            SchemaProperties named = new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true,
                    schema);
            // the pool names the schema itself (it is not there yet): the migrator creates it through the same pool
            TestSchemaServices.migrator(pool, named, java.time.Clock.systemUTC()).migrate();
            TestSchemaServices.verifier(pool, named).verify();
        }
        assertThat(registeredDrivers()).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0419")
    @Test
    @org.junit.jupiter.api.DisplayName("DBN-004 the pool asks for READ_COMMITTED with the JDBC standard name, whatever default the DBMS has; "
            + "its connections report it")
    void dbn004_thePoolIsReadCommitted(Databases databases) throws SQLException {
        TestDatabaseSettings settings = databases.database().settings();
        String url = settings.url();
        DriverRegistration registration = LOADER.describe(DRIVER_JAR, PostgresDriver.CLASS_NAME, url, NOW);
        LedgerJdbcProperties properties = new LedgerJdbcProperties(url, settings.user(),
                settings.ownerPassword().orElse(null), 2, registration);
        try (RegisteredDriver registered = LOADER.load(registration);
                HikariDataSource pool = DriverDataSources.create(registered, properties, "ledger")) {
            // red before the fix: the pool left the isolation to the default of the DBMS (null here)
            assertThat(pool.getTransactionIsolation()).isEqualTo("TRANSACTION_READ_COMMITTED");
            try (Connection c = pool.getConnection()) {
                assertThat(c.getTransactionIsolation()).isEqualTo(Connection.TRANSACTION_READ_COMMITTED);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0414")
    @DisplayName("DRV-008: a jar that changed since registration is refused before any connection")
    @Test
    void drv008_aJarThatChangedSinceRegistrationIsRefusedBeforeAnyConnection() {
        DriverRegistration registration = new DriverRegistration(DRIVER_JAR, PostgresDriver.CLASS_NAME,
                "0".repeat(64), NOW);
        InfrastructureException thrown = catchThrowableOfType(InfrastructureException.class,
                () -> LOADER.load(registration).close());
        assertThat(thrown.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
        assertThat(thrown.args().getFirst()).contains("digest mismatch").contains(DRIVER_JAR.toString());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0400")
    @DisplayName("DRV-009: a jar that is gone is refused with its path")
    @Test
    void drv009_aJarThatIsGoneIsRefusedWithItsPath() throws IOException {
        Path copy = OwnerOnlyFiles.copy(DRIVER_JAR, temp.resolve("gone.jar"));
        DriverRegistration registration = LOADER.describe(copy, PostgresDriver.CLASS_NAME, "jdbc:postgresql://127.0.0.1:1/g", NOW);
        Files.delete(copy);
        InfrastructureException thrown = catchThrowableOfType(InfrastructureException.class,
                () -> LOADER.load(registration).close());
        assertThat(thrown.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
        assertThat(thrown.args().getFirst()).contains(copy.toString());
    }

    static Stream<DriverRegistration> unfinishedRegistrations() {
        return Stream.of(new DriverRegistration(null, null, null, null),
                new DriverRegistration(null, "  ", null, null));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0398")
    @DisplayName("DRV-012: without a registration the start fails fast and names the command")
    @ParameterizedTest
    @MethodSource("unfinishedRegistrations")
    void drv012_withoutARegistrationTheStartFailsFastAndNamesTheCommand(DriverRegistration none) {
        InfrastructureException thrown = catchThrowableOfType(InfrastructureException.class,
                () -> LOADER.load(none).close());
        assertThat(thrown.code()).isEqualTo(InfrastructureCode.DRIVER_NOT_CONFIGURED);
        assertThat(thrown.getMessage()).contains("driver-register");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0403")
    @Test
    void drv012_aHalfFilledRegistrationNamesTheMissingKey() {
        InfrastructureException thrown = catchThrowableOfType(InfrastructureException.class,
                () -> LOADER.load(new DriverRegistration(DRIVER_JAR, null, null, null)).close());
        assertThat(thrown.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
        assertThat(thrown.args().getFirst()).contains("ledger.jdbc.driver.class-name");
    }

    /** DRV-017 (changed by SFR-030): who may write the jar is not looked at, the jar loads. */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0407")
    @Test
    void drv017_aJarThatOthersCanWriteIsLoaded() throws IOException {
        assumeTrue(temp.getFileSystem().supportedFileAttributeViews().contains("posix"), "needs POSIX permissions");
        Path copy = OwnerOnlyFiles.copy(DRIVER_JAR, temp.resolve("writable.jar"));
        Files.setPosixFilePermissions(copy, PosixFilePermissions.fromString("rw-rw-r--"));
        DriverRegistration registration = LOADER.describe(copy, PostgresDriver.CLASS_NAME, "jdbc:postgresql://127.0.0.1:1/w", NOW);
        assertThat(registration.sha256()).isEqualTo(sha(copy));
    }


    private static boolean hasAcl(Path path) {
        return path.getFileSystem().supportedFileAttributeViews().contains("acl");
    }

    private static boolean hasPosix(Path path) {
        return path.getFileSystem().supportedFileAttributeViews().contains("posix");
    }

    /** DRV-030 (changed by SFR-030): a directory that the group or others can write is not looked at, the jar in it loads. */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0401")
    @DisplayName("DRV-030: a directory that others can write is not refused")
    @Test
    void drv030_aDirectoryThatOthersCanWriteIsNotRefused() throws IOException {
        assumeTrue(hasPosix(temp), "needs POSIX permissions");
        Path directory = OwnerOnlyFiles.restrict(Files.createDirectory(temp.resolve("drivers-open")));
        Path jar = OwnerOnlyFiles.copy(DRIVER_JAR, directory.resolve("postgresql.jar"));
        LOADER.describe(jar, PostgresDriver.CLASS_NAME, "jdbc:postgresql://127.0.0.1:1/dir-ok", NOW);

        for (String mode : List.of("rwxrwx---", "rwx---rwx", "rwx-w----", "rwx----w-")) {
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString(mode));
            DriverRegistration registration = LOADER.describe(jar, PostgresDriver.CLASS_NAME, "jdbc:postgresql://127.0.0.1:1/dir", NOW);
            assertThat(registration.sha256()).as(mode).isEqualTo(sha(jar));
        }
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
    }

    /**
     * DRV-031 (changed by SFR-030): with ACLs, an entry that lets another account change the jar or its directory is not looked
     * at either: the jar loads whatever the entry holds.
     */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0416")
    @DisplayName("DRV-031: a jar or directory that another account can write is not refused by acl")
    @Test
    void drv031_aJarOrDirectoryThatAnotherAccountCanWriteIsNotRefusedByAcl() throws IOException {
        assumeTrue(hasAcl(temp) && !hasPosix(temp), "needs ACLs");
        UserPrincipal everyone = temp.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName("Everyone");
        for (boolean onDirectory : new boolean[] {true, false}) {
            Path directory = OwnerOnlyFiles.restrict(Files.createDirectory(temp.resolve("acl-" + onDirectory)));
            Path jar = OwnerOnlyFiles.copy(DRIVER_JAR, directory.resolve("postgresql.jar"));
            Path target = onDirectory ? directory : jar;
            AclFileAttributeView view = Files.getFileAttributeView(target, AclFileAttributeView.class);
            List<AclEntry> original = view.getAcl();

            view.setAcl(withEntry(original, everyone, AclEntryPermission.READ_DATA, AclEntryPermission.READ_ATTRIBUTES,
                    AclEntryPermission.READ_ACL, AclEntryPermission.SYNCHRONIZE));
            LOADER.describe(jar, PostgresDriver.CLASS_NAME, "jdbc:postgresql://127.0.0.1:1/acl-read-" + onDirectory, NOW);

            for (AclEntryPermission change : List.of(AclEntryPermission.WRITE_DATA, AclEntryPermission.APPEND_DATA,
                    AclEntryPermission.DELETE, AclEntryPermission.WRITE_ACL, AclEntryPermission.WRITE_OWNER)) {
                view.setAcl(withEntry(original, everyone, AclEntryPermission.READ_DATA, change));
                DriverRegistration registration = LOADER.describe(jar, PostgresDriver.CLASS_NAME,
                        "jdbc:postgresql://127.0.0.1:1/acl", NOW);
                assertThat(registration.sha256()).as("%s on the %s", change, onDirectory ? "directory" : "jar").isEqualTo(sha(jar));
            }
            view.setAcl(original);
            LOADER.describe(jar, PostgresDriver.CLASS_NAME, "jdbc:postgresql://127.0.0.1:1/acl-again-" + onDirectory, NOW);
        }
    }

    private static List<AclEntry> withEntry(List<AclEntry> original, UserPrincipal who, AclEntryPermission... permissions) {
        List<AclEntry> entries = new ArrayList<>(original);
        entries.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(who)
                .setPermissions(EnumSet.copyOf(List.of(permissions))).build());
        return entries;
    }

    // DRV-032 (audit2 N4, S3: a directory whose ACL has no entry at all is refused) was removed by SFR-030: the ACL of the directory
    // of the jar is no longer looked at. The case cannot be kept as "loads": the directory would grant nobody anything.

    /** DRV-033 (changed by SFR-031): the jar is opened once and a link to a jar is followed: it loads and its digest is the jar's. */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0424")
    @DisplayName("SFR-031: a symbolic link to a jar is followed")
    @Test
    void drv033_aSymbolicLinkToAJarIsFollowed() {
        Path link = temp.resolve("link.jar");
        try {
            Files.createSymbolicLink(link, DRIVER_JAR);
        } catch (UnsupportedOperationException | IOException cannot) {
            throw new TestAbortedException("this file system cannot make symbolic links here: " + cannot, cannot);
        }
        DriverRegistration registration = LOADER.describe(link, PostgresDriver.CLASS_NAME, "jdbc:postgresql://127.0.0.1:1/link", NOW);
        assertThat(registration.sha256()).isEqualTo(sha(DRIVER_JAR));
    }

    /**
     * SFR-030: the jar and its directory opened to other accounts with write rights (an ALLOW entry of Authenticated Users, or
     * group and other bits) load: the loader does not look at who may write them.
     */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0413")
    @Test
    void sfr030_aJarAndADirectoryOpenedToOtherAccountsLoad() throws IOException {
        assumeTrue(BroadAccess.supported(temp), "the file system has neither POSIX permissions nor ACLs");
        Path directory = OwnerOnlyFiles.restrict(Files.createDirectory(temp.resolve("drivers-broad")));
        Path jar = OwnerOnlyFiles.copy(DRIVER_JAR, directory.resolve("postgresql.jar"));
        BroadAccess.open(directory);
        BroadAccess.open(jar);
        assertThat(BroadAccess.reachedByOthers(directory)).isTrue();
        assertThat(BroadAccess.reachedByOthers(jar)).isTrue();

        DriverRegistration registration = LOADER.describe(jar, PostgresDriver.CLASS_NAME, "jdbc:postgresql://127.0.0.1:1/broad", NOW);

        assertThat(registration.sha256()).isEqualTo(sha(jar));
        try (RegisteredDriver driver = LOADER.load(registration)) {
            assertThat(driver).isNotNull();
        }
    }

    /** SFR-032: a directory and an empty file at the place of the jar are refused with DRIVER_INVALID (DRV-002 and DRV-003 keep the other forms). */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0411")
    @DisplayName("SFR-032: a directory or an empty file at the jar path is refused")
    @Test
    void sfr032_aDirectoryOrAnEmptyFileAtTheJarPathIsRefused() throws IOException {
        Path directory = Files.createDirectory(temp.resolve("jar-is-a-directory.jar"));
        Path empty = Files.createFile(temp.resolve("empty.jar"));

        assertThat(codeOf(describing(directory, PostgresDriver.CLASS_NAME, "jdbc:postgresql://127.0.0.1:1/d")))
                .isEqualTo(InfrastructureCode.DRIVER_INVALID);
        assertThat(codeOf(describing(empty, PostgresDriver.CLASS_NAME, "jdbc:postgresql://127.0.0.1:1/e")))
                .isEqualTo(InfrastructureCode.DRIVER_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0412")
    @DisplayName("DRV-018: only the named class is initialised when two drivers share a jar (the other one fails when initialised)")
    @Test
    void drv018_onlyTheNamedClassIsLoadedWhenTwoDriversShareAJar() throws SQLException {
        DriverRegistration registration = LOADER.describe(fakeJar(), FakeDriverA.class.getName(), "jdbc:fake:x", NOW);

        assertThat(registration.className()).isEqualTo(FakeDriverA.class.getName());
        try (RegisteredDriver driver = LOADER.load(registration)) {
            assertThat(driver.driver().getClass().getName()).isEqualTo(FakeDriverA.class.getName());
            assertThat(driver.driver().acceptsURL("jdbc:fake:x")).isTrue();
        }
        assertThat(codeOf(describing(fakeJar(), FakeDriverB.class.getName(), "jdbc:fake:x")))
                .as("the jar's other driver fails when it is initialised, so a loader that initialised it would fail")
                .isEqualTo(InfrastructureCode.DRIVER_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0406")
    @DisplayName("DRV-019: closing releases the jar so it can be deleted")
    @Test
    void drv019_closingReleasesTheJarSoItCanBeDeleted(Databases databases) throws IOException, SQLException {
        Path copy = OwnerOnlyFiles.copy(DRIVER_JAR, temp.resolve("release.jar"));
        TestDatabaseSettings settings = databases.database().settings();
        String url = settings.url();
        DriverRegistration registration = LOADER.describe(copy, PostgresDriver.CLASS_NAME, url, NOW);
        try (RegisteredDriver registered = LOADER.load(registration);
                HikariDataSource pool = DriverDataSources.create(registered,
                        new LedgerJdbcProperties(url, settings.user(), settings.ownerPassword().orElse(null), 1,
                                registration), "ledger");
                Connection c = pool.getConnection()) {
            assertThat(c.isValid(2)).isTrue();
        }
        Files.delete(copy);
        assertThat(copy).doesNotExist();
    }

    private static final Path TEMPORARY_DIRECTORY = Path.of(System.getProperty("java.io.tmpdir"));

    /** The files of {@code directory} that look like a jar: the private copy of a loader is one of them. */
    private static Set<Path> jarsIn(Path directory) throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            return files.filter(file -> file.getFileName().toString().endsWith(".jar")).collect(Collectors.toSet());
        }
    }

    /**
     * A new folder of this test for the private copies of the loader under test. The temporary-file directory cannot be
     * counted: the other test JVMs of the build (and any other process of the account) make and delete their own driver
     * copies there at any time.
     */
    private Path privateCopies() throws IOException {
        return Files.createDirectory(temp.resolve("copies"));
    }

    /** The file that the classes of an open driver are loaded from: its private copy. */
    private static Path copyOf(RegisteredDriver driver) {
        return locationOf(driver.driver().getClass());
    }

    /**
     * The life of the private copy, counted in {@code copies}, the folder of {@code loader}: {@code describe} leaves no
     * copy, {@code load} leaves exactly one while the driver is open (the file the classes come from) and none after
     * {@code close}. {@code elsewhere} runs while the driver is open, after the copy was counted.
     */
    private void assertTheCopyLifecycle(DriverLoader loader, Path copies, Runnable elsewhere) throws Exception {
        Path registered = OwnerOnlyFiles.copy(fakeJar(), temp.resolve("lifecycle.jar"));
        Set<Path> before = jarsIn(copies);

        DriverRegistration registration = loader.describe(registered, FakeDriverA.class.getName(), "jdbc:fake:x", NOW);
        assertThat(jarsIn(copies)).as("describe closes its driver and leaves no copy").isEqualTo(before);

        try (RegisteredDriver driver = loader.load(registration)) {
            Set<Path> added = jarsIn(copies).stream().filter(file -> !before.contains(file))
                    .collect(Collectors.toSet());
            assertThat(added).as("one private copy while the driver is open").hasSize(1);
            Path copy = added.iterator().next();
            assertThat(Files.isSameFile(copy, copyOf(driver))).as("the classes come from that copy").isTrue();
            if (temp.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                assertThat(Files.getPosixFilePermissions(copy))
                        .isEqualTo(PosixFilePermissions.fromString("rw-------"));
            }
            elsewhere.run();
        }
        assertThat(jarsIn(copies)).as("closing the driver removes the copy").isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0410")
    @DisplayName("ADM-062 / DRV-025: the classes come from a private copy of the bytes that were hashed")
    @Test
    void drv025_theClassesComeFromAPrivateCopyOfTheBytesThatWereHashed() throws Exception {
        Path registered = OwnerOnlyFiles.copy(fakeJar(), temp.resolve("swapped-after-load.jar"));
        DriverRegistration registration = LOADER.describe(registered, FakeDriverA.class.getName(), "jdbc:fake:x",
                NOW);
        try (RegisteredDriver driver = LOADER.load(registration)) {
            Path source = Path.of(driver.driver().getClass().getProtectionDomain().getCodeSource().getLocation()
                    .toURI());
            assertThat(Files.isSameFile(source, registered)).as("the classes are not read from the registered file")
                    .isFalse();
            Files.write(registered, Files.readAllBytes(DRIVER_JAR));
            Class<?> notLoadedYet = driver.driver().getClass().getClassLoader().loadClass(FakeDriverB.class.getName());
            assertThat(notLoadedYet.getName()).as("still the old bytes after the file was overwritten")
                    .isEqualTo(FakeDriverB.class.getName());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0402")
    @DisplayName("ADM-062 / DRV-026: the registered file can be deleted while the driver is open")
    @Test
    void drv026_theRegisteredFileCanBeDeletedWhileTheDriverIsOpen() throws Exception {
        Path registered = OwnerOnlyFiles.copy(fakeJar(), temp.resolve("deleted-while-open.jar"));
        DriverRegistration registration = LOADER.describe(registered, FakeDriverA.class.getName(), "jdbc:fake:x",
                NOW);
        try (RegisteredDriver driver = LOADER.load(registration)) {
            Files.delete(registered);
            assertThat(registered).doesNotExist();
            assertThat(driver.driver().acceptsURL("jdbc:fake:y")).isTrue();
            assertThat(driver.driver().getClass().getClassLoader().loadClass(FakeDriverB.class.getName()))
                    .isNotNull();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0404")
    @DisplayName("ADM-062 / DRV-027: the private copy exists while the driver is open and is gone afterwards")
    @Test
    void drv027_thePrivateCopyExistsWhileTheDriverIsOpenAndIsGoneAfterwards() throws Exception {
        Path copies = privateCopies();
        assertTheCopyLifecycle(DriverLoaders.copyingInto(copies), copies, () -> { });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0423")
    @DisplayName("DCP-01: the count of the private copy ignores the copies that other loaders make and delete in the "
            + "shared temporary-file directory")
    @Test
    void drv027_theCountIgnoresTheCopiesOfOtherLoaders() throws Exception {
        // Another test JVM of the build, modeled by a loader of the product: its copies go to the shared temporary-file
        // directory. One is open before the count starts; while the driver under test is open it is closed and another
        // one is opened.
        Path elsewhere = OwnerOnlyFiles.copy(fakeJar(), temp.resolve("other-jvm.jar"));
        DriverRegistration other = new DriverRegistration(elsewhere, FakeDriverA.class.getName(), sha(elsewhere), NOW);
        List<RegisteredDriver> open = new ArrayList<>(List.of(LOADER.load(other)));
        Path firstForeignCopy = copyOf(open.getFirst());
        assertThat(Files.isSameFile(firstForeignCopy.getParent(), TEMPORARY_DIRECTORY))
                .as("the product copies into the temporary-file directory").isTrue();
        try {
            Path copies = privateCopies();
            assertTheCopyLifecycle(DriverLoaders.copyingInto(copies), copies, () -> {
                open.removeFirst().close();
                open.add(LOADER.load(other));
            });
            assertThat(firstForeignCopy).as("the other loader deleted its copy while the count ran").doesNotExist();
            assertThat(copyOf(open.getFirst())).as("and made a new one").exists();
        } finally {
            open.forEach(RegisteredDriver::close);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0408")
    @DisplayName("DRV-027: a refused load leaves no copy")
    @Test
    void drv027_aRefusedLoadLeavesNoCopy() throws IOException {
        Path registered = OwnerOnlyFiles.copy(fakeJar(), temp.resolve("refused.jar"));
        Path notAnArchive = OwnerOnlyFiles.write(temp.resolve("refused-text.jar"),
                "this is not an archive".getBytes(StandardCharsets.UTF_8));
        Path copies = privateCopies();
        DriverLoader loader = DriverLoaders.copyingInto(copies);
        Set<Path> before = jarsIn(copies);

        assertThat(codeOf(catchThrowableOfType(InfrastructureException.class, () -> loader.load(
                new DriverRegistration(registered, FakeDriverA.class.getName(), "0".repeat(64), NOW)).close())))
                .isEqualTo(InfrastructureCode.DRIVER_INVALID);
        assertThat(codeOf(catchThrowableOfType(InfrastructureException.class, () -> loader.load(
                new DriverRegistration(notAnArchive, FakeDriverA.class.getName(), sha(notAnArchive), NOW)).close())))
                .isEqualTo(InfrastructureCode.DRIVER_INVALID);
        assertThat(codeOf(catchThrowableOfType(InfrastructureException.class, () -> loader.load(
                new DriverRegistration(registered, "org.veridger.database.fake.Missing", sha(registered), NOW)).close())))
                .isEqualTo(InfrastructureCode.DRIVER_INVALID);

        assertThat(jarsIn(copies)).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0421")
    @DisplayName("DRV-029: a jar path with a placeholder is refused by the loader")
    @Test
    void drv029_aJarPathWithAPlaceholderIsRefusedByTheLoader() throws IOException {
        Path directory = Files.createDirectory(temp.resolve("${x}"));
        Path jar = OwnerOnlyFiles.copy(DRIVER_JAR, directory.resolve("postgresql.jar"));

        InfrastructureException described = describing(jar, PostgresDriver.CLASS_NAME, "jdbc:postgresql://127.0.0.1:1/p");
        InfrastructureException loaded = catchThrowableOfType(InfrastructureException.class,
                () -> LOADER.load(new DriverRegistration(jar, PostgresDriver.CLASS_NAME, sha(jar), NOW)).close());

        assertThat(described).as("describe refuses a path with ${").isNotNull();
        assertThat(codeOf(described)).isEqualTo(InfrastructureCode.DRIVER_INVALID);
        assertThat(described.args().getFirst()).contains("${");
        assertThat(loaded).as("load refuses a path with ${").isNotNull();
        assertThat(codeOf(loaded)).isEqualTo(InfrastructureCode.DRIVER_INVALID);
        assertThat(loaded.args().getFirst()).contains("${");
    }

    /** A registration file and what starting an application from it must do. */
    private record RegistrationFile(String name, String yaml, @Nullable ErrorCode failure) {
        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<RegistrationFile> registrationFiles() {
        String jar = DRIVER_JAR.toString();
        String sha = sha(DRIVER_JAR);
        // A YAML single-quoted scalar keeps the path exactly as the file system writes it.
        // the complete registration connects to the test database (the URL of the test settings); the others stop before
        String url = TestDatabaseSettings.fromSystemProperties().url();
        String head = "ledger:\n  jdbc:\n    url: " + url + "\n    driver:\n      jar: '" + jar + "'\n";
        return Stream.of(
                new RegistrationFile("complete", head + "      class-name: org.postgresql.Driver\n      sha256: " + sha
                        + "\n      registered-at: 2026-11-05T10:00:00Z\n", null),
                new RegistrationFile("without digest", head + "      class-name: org.postgresql.Driver\n",
                        InfrastructureCode.DRIVER_INVALID),
                new RegistrationFile("without class", head + "      sha256: " + sha + "\n",
                        InfrastructureCode.DRIVER_INVALID),
                new RegistrationFile("relative jar path", "ledger:\n  jdbc:\n    url: " + url + "\n    driver:\n"
                        + "      jar: relative/driver.jar\n      class-name: org.postgresql.Driver\n      sha256: " + sha + "\n",
                        InfrastructureCode.DRIVER_INVALID),
                new RegistrationFile("nothing registered", "ledger:\n  jdbc:\n    url: " + url + "\n",
                        InfrastructureCode.DRIVER_NOT_CONFIGURED));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1099")
    @DisplayName("DRV-024: the registration file is read through config import and an incomplete one fails fast")
    @ParameterizedTest
    @MethodSource("registrationFiles")
    void drv021_theRegistrationFileIsReadThroughConfigImportAndAnIncompleteOneFailsFast(RegistrationFile file)
            throws IOException {
        Path yaml = Files.writeString(temp.resolve("jdbc-driver.yaml"), file.yaml());
        // the account of the test database; the password (when a password file is set) is handed over as a property value and
        // appears in no message of this test; one connection is enough for the check below
        TestDatabaseSettings settings = TestDatabaseSettings.fromSystemProperties();
        List<String> properties = new ArrayList<>(List.of("spring.config.import=file:" + yaml.toUri().getPath(),
                "spring.main.banner-mode=off", "logging.level.root=WARN", "ledger.jdbc.username=" + settings.user(),
                "ledger.jdbc.pool-size=1"));
        settings.ownerPassword().ifPresent(password -> properties.add("ledger.jdbc.password=" + password));
        Throwable failure = catchThrowable(() -> {
            try (ConfigurableApplicationContext context = new SpringApplicationBuilder(
                    LedgerDataSourceConfiguration.class).web(WebApplicationType.NONE)
                    .properties(properties.toArray(String[]::new)).run()) {
                DataSource dataSource = context.getBean(DataSource.class);
                try (Connection c = dataSource.getConnection()) {
                    assertThat(c.isValid(2)).isTrue();
                }
            }
        });
        assertThat(failure == null ? null : codeOf(NestedExceptionUtils.getMostSpecificCause(failure)))
                .isEqualTo(file.failure());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0409")
    @DisplayName("DRV-024: a jar value that is not a path stops the start with the binding failure naming the key")
    @Test
    void drv024_aJarValueThatIsNotAPathStopsTheStartWithTheBindingFailureNamingTheKey() throws IOException {
        Path yaml = Files.writeString(temp.resolve("jdbc-driver-bad-path.yaml"), """
                ledger:
                  jdbc:
                    url: jdbc:postgresql://127.0.0.1:1/cfg
                    driver:
                      jar: "bad\\0path.jar"
                      class-name: org.postgresql.Driver
                """);
        Throwable failure = catchThrowableOfType(Throwable.class, () -> {
            try (ConfigurableApplicationContext context = new SpringApplicationBuilder(
                    LedgerDataSourceConfiguration.class).web(WebApplicationType.NONE)
                    .properties("spring.config.import=file:" + yaml.toUri().getPath(), "spring.main.banner-mode=off",
                            "logging.level.root=WARN").run()) {
                assertThat(context.isRunning()).isFalse();
            }
        });
        assertThat(failure).isNotNull();
        Throwable cause = failure;
        while (cause != null && !(cause instanceof BindException)) {
            cause = cause.getCause();
        }
        assertThat(cause).isInstanceOf(BindException.class);
        ConfigurationProperty property = ((BindException) cause).getProperty();
        assertThat(property).as("the property that could not be bound").isNotNull();
        assertThat(property.getName().toString()).isEqualTo("ledger.jdbc.driver.jar");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0417")
    @Test
    void perfDb13_poolTimingPropertiesApplyToHikariIncludingZeroKeepalive() throws IOException {
        TestDatabaseSettings settings = TestDatabaseSettings.fromSystemProperties();
        String jar = DRIVER_JAR.toString();
        String sha = sha(DRIVER_JAR);
        Path yaml = Files.writeString(temp.resolve("jdbc-driver-pool-timing.yaml"),
                "ledger:\n  jdbc:\n    url: " + settings.url() + "\n    driver:\n      jar: '" + jar
                        + "'\n      class-name: org.postgresql.Driver\n      sha256: " + sha
                        + "\n      registered-at: 2026-11-05T10:00:00Z\n");
        List<String> baseProps = new ArrayList<>(List.of("spring.config.import=file:" + yaml.toUri().getPath(),
                "spring.main.banner-mode=off", "logging.level.root=WARN", "ledger.jdbc.username=" + settings.user(),
                "ledger.jdbc.pool-size=1"));
        settings.ownerPassword().ifPresent(password -> baseProps.add("ledger.jdbc.password=" + password));

        // Default keepalive-time-ms=0 must override HikariCP 7's 120,000 ms default.
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(LedgerDataSourceConfiguration.class)
                .web(WebApplicationType.NONE).properties(baseProps.toArray(String[]::new)).run()) {
            HikariDataSource pool = (HikariDataSource) context.getBean(DataSource.class);
            assertThat(pool.getConnectionTimeout()).isEqualTo(30_000L);
            assertThat(pool.getIdleTimeout()).isEqualTo(600_000L);
            assertThat(pool.getKeepaliveTime()).isEqualTo(0L);
        }

        // Explicit pool timing overrides propagate directly to HikariDataSource.
        List<String> customProps = new ArrayList<>(baseProps);
        customProps.add("ledger.jdbc.connection-timeout-ms=5000");
        customProps.add("ledger.jdbc.idle-timeout-ms=120000");
        customProps.add("ledger.jdbc.keepalive-time-ms=45000");
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(LedgerDataSourceConfiguration.class)
                .web(WebApplicationType.NONE).properties(customProps.toArray(String[]::new)).run()) {
            HikariDataSource pool = (HikariDataSource) context.getBean(DataSource.class);
            assertThat(pool.getConnectionTimeout()).isEqualTo(5_000L);
            assertThat(pool.getIdleTimeout()).isEqualTo(120_000L);
            assertThat(pool.getKeepaliveTime()).isEqualTo(45_000L);
        }
    }
}
