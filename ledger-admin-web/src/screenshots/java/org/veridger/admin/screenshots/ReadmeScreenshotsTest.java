// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.screenshots;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.filter.annotation.TypeExcludeFilters;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.unit.DataSize;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.LedgerAdminApplication;
import org.veridger.admin.support.AdminTestInfrastructure;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.DevToolsBrowser;
import org.veridger.admin.support.StandInMcpServer;
import org.veridger.application.attachment.AttachmentKeys;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.PrivateFiles;
import org.veridger.testing.database.TestDatabaseScanFilter;
import org.veridger.testing.database.TestDriverRegistration;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;

/**
 * Captures the admin console screenshots of the README ({@code ./gradlew :ledger-admin-web:readmeScreenshots}, see
 * docs/development.md). The real admin web runs on a loopback port against a fresh schema of the test database, built by the
 * real schema files, with the owner's token sign-in; {@link DemoLedger} writes the fictional demo project through the services;
 * the headless browser of the script tests signs in on the login page like the owner and takes each picture with a fixed
 * window, the light color scheme, the {@code en-US} language and the UTC time zone. The clock of the application stands still,
 * so a second run writes the same pictures.
 *
 * <p>The admin token is made for the run and is never shown or written; the attachments live in a temporary folder of the run.
 */
@VeridgerKind("INT")
@ContextConfiguration(initializers = {ClonedDatabaseInitializer.class, TestDriverRegistration.class})
@SpringBootTest(classes = LedgerAdminApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {AdminTestSettings.AGENT_TOKEN_PROPERTY, AdminTestSettings.INSECURE_COOKIE,
            AdminTestSettings.QUIET_BANNER, AdminTestSettings.QUIET_LOG, AdminTestSettings.NO_JMX,
            "ledger.admin.sign-in=token", "ledger.admin.update.enabled=false"})
@TypeExcludeFilters(TestDatabaseScanFilter.class)
@Import({AdminTestInfrastructure.class, DemoLedger.class})
class ReadmeScreenshotsTest {

    /** The folder the pictures are written to: docs/screenshots of the repository, given by the Gradle task. */
    private static final String DIRECTORY_PROPERTY = "ledger.screenshots.directory";
    private static final int WIDTH = 1440;
    private static final int HEIGHT = 900;
    private static final int COMPACT_WIDTH = 390;
    private static final int COMPACT_HEIGHT = 844;
    private static final String TOKEN = token();
    private static final Path WORK = temporaryFolder();
    private static final StandInMcpServer MCP = StandInMcpServer.start();

    @LocalServerPort
    private int port;

    @Autowired
    private DemoLedger demo;

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("ledger.admin.token", () -> TOKEN);
        registry.add("ledger.admin.mcp.health-url", MCP::healthUrl);
        Path attachments = WORK.resolve("attachments");
        Path keys = WORK.resolve("keys");
        String keyId = attachmentKey(attachments, keys);
        registry.add("ledger.attachments.directory", attachments::toString);
        registry.add("ledger.attachments.key-directory", keys::toString);
        registry.add("ledger.attachments.active-key-id", () -> keyId);
    }

    @Test
    @DisplayName("writes the overview, the issue detail and the release criteria of the demo project as PNG")
    void capture() throws Exception {
        Path directory = Path.of(System.getProperty(DIRECTORY_PROPERTY, ""));
        assertThat(directory).as(DIRECTORY_PROPERTY).isAbsolute();
        DemoLedger.Loaded loaded = demo.load();
        String base = "http://127.0.0.1:" + port;
        try (DevToolsBrowser browser = DevToolsBrowser.start(WORK.resolve("browser"), WIDTH, HEIGHT); MCP) {
            browser.open(base + "/login");
            browser.submit("""
                    (() => {
                      const field = document.getElementById("token");
                      field.value = %s;
                      field.form.requestSubmit();
                      return true;
                    })()""".formatted(quotedToken()));
            assertThat(browser.evaluate("location.pathname").asString()).as("signed in").isNotEqualTo("/login");

            browser.open(base + "/?project=" + DemoLedger.PROJECT);
            browser.capture(directory.resolve("project-overview.png"), HEIGHT);
            browser.open(base + "/issues/" + URLEncoder.encode(loaded.issue(), StandardCharsets.UTF_8));
            browser.capture(directory.resolve("issue-detail.png"), HEIGHT);
            browser.open(base + "/criteria?project=" + DemoLedger.PROJECT);
            browser.capture(directory.resolve("release-criteria.png"), HEIGHT);

            browser.setViewport(COMPACT_WIDTH, COMPACT_HEIGHT, true);
            browser.open(base + "/?project=" + DemoLedger.PROJECT);
            browser.capture(directory.resolve("project-overview-mobile.png"), COMPACT_HEIGHT);
            browser.open(base + "/issues/" + URLEncoder.encode(loaded.issue(), StandardCharsets.UTF_8));
            browser.capture(directory.resolve("issue-detail-mobile.png"), COMPACT_HEIGHT);
        }
    }

    /**
     * Removes the folder that this run made for itself (the attachments and their key; the browser removes its own profile). The
     * store seals an attachment by making its file read-only, which on Windows also refuses its deletion, so that flag is cleared
     * first.
     */
    @AfterAll
    static void removeWork() throws IOException {
        List<Path> entries;
        try (Stream<Path> walk = Files.walk(WORK)) {
            entries = walk.sorted(Comparator.reverseOrder()).toList();
        }
        for (Path entry : entries) {
            // a read-only file of a file system with DOS attributes cannot be deleted until the attribute is cleared
            boolean dos = entry.getFileSystem().supportedFileAttributeViews().contains("dos");
            if (dos && Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                Files.setAttribute(entry, "dos:readonly", false, LinkOption.NOFOLLOW_LINKS);
            }
            Files.deleteIfExists(entry);
        }
    }

    /** A token of this run only: 32 random bytes in hexadecimal. */
    private static String token() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return java.util.HexFormat.of().formatHex(bytes);
    }

    /** {@link #TOKEN} as a JavaScript string literal. */
    private static String quotedToken() {
        return "\"" + TOKEN.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static Path temporaryFolder() {
        try {
            return Files.createTempDirectory("veridger-screenshots");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The key of the attachments of the run, made as the product makes one. */
    private static String attachmentKey(Path attachments, Path keys) {
        AttachmentProperties properties = new AttachmentProperties(attachments, keys, "placeholder",
                DataSize.ofMegabytes(64), DataSize.ofMegabytes(512), DataSize.ofGigabytes(10), 4, DataSize.ofMegabytes(64),
                Duration.ofMinutes(10), Duration.ofHours(24), Duration.ofMinutes(1));
        return new AttachmentKeys(properties, new PrivateFiles(), new SecureRandom()).create();
    }
}
