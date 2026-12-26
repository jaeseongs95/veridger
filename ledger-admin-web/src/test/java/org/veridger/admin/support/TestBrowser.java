// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.util.FileSystemUtils;

/**
 * The one browser of a test class with one instance, and a folder for it: started before the first test, closed and deleted after
 * the last. Each page has cookies, storage and a cache of its own in it.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class TestBrowser implements BeforeAllCallback, AfterAllCallback {

    /** Starts the browser of a class in its folder. */
    private interface Start {
        DevToolsBrowser in(Path folder) throws Exception;
    }

    private final Start start;
    private @Nullable Path folder;
    private @Nullable DevToolsBrowser browser;

    /** A browser for the pages of a server that runs. */
    public static TestBrowser ofPages(int width, int height) {
        return new TestBrowser(folder -> DevToolsBrowser.start(folder, width, height));
    }

    /** A browser for pages that the tests write to {@link #folder}, next to these scripts and the styles of the console. */
    public static TestBrowser ofFiles(List<String> scripts) {
        return new TestBrowser(folder -> {
            StaticAssets.copy(folder, scripts, StaticAssets.STYLES);
            return DevToolsBrowser.startForFiles(folder.resolve("browser"), 1280, 800);
        });
    }

    @Override
    public void beforeAll(ExtensionContext context) throws Exception {
        Path made = Files.createTempDirectory("test-browser");
        folder = made;
        browser = start.in(made);
    }

    @Override
    public void afterAll(ExtensionContext context) throws Exception {
        try {
            if (browser != null) {
                browser.close();
            }
        } finally {
            FileSystemUtils.deleteRecursively(folder);
        }
    }

    public DevToolsBrowser get() {
        return Objects.requireNonNull(browser, "the browser runs from before the first test to after the last");
    }

    public Path folder() {
        return Objects.requireNonNull(folder, "the folder is there from before the first test on");
    }
}
