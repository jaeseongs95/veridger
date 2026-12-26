// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * The scripts and style sheets of the application, laid out next to a page that a test opens from the disk. The script of the
 * pages is a tree of modules ({@link #MODULES}, entry {@code admin/main.js}) that a page loads with
 * {@code <script type="module">}; the browser of the tests may load them from files ({@link HeadlessBrowser}).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class StaticAssets {

    /** The folder of the module scripts of the pages, under {@code static/js}. */
    public static final String MODULES = "admin/";
    /** The Tabulator library that turns the tables of the lists into grids, under {@code static/js}. */
    public static final String GRIDS = "vendor/tabulator.min.js";
    /** The script that sets the theme before the page is drawn, under {@code static/js}. */
    public static final String THEME = "theme-init.js";
    /** The six style sheets of the pages in their layer order, under {@code static/css}. */
    public static final List<String> STYLES = List.of("tokens.css", "base.css", "layout.css", "components.css", "pages.css",
            "utilities.css");

    /**
     * Copies {@code scripts} (files of {@code static/js}, or folders when they end with "/") into {@code js} and
     * {@code styles} (of {@code static/css}) into {@code css} of {@code dir}. A script that a page names but that is not
     * copied is not found, so the page runs without it (without {@link #GRIDS}, the tables of the lists stay tables).
     */
    public static void copy(Path dir, List<String> scripts, List<String> styles) throws IOException {
        Files.createDirectories(dir.resolve("js"));
        Files.createDirectories(dir.resolve("css"));
        for (String script : scripts) {
            if (script.endsWith("/")) {
                copyFolder(script, dir.resolve("js"));
            } else {
                copyResource(new ClassPathResource("static/js/" + script), dir.resolve("js").resolve(script));
            }
        }
        for (String style : styles) {
            copyResource(new ClassPathResource("static/css/" + style), dir.resolve("css").resolve(style));
        }
    }

    /** {@code html} with the addresses of its scripts and style sheets relative to the directory of the page. */
    public static String relative(String html) {
        return html.replace("=\"/js/", "=\"js/").replace("=\"/css/", "=\"css/");
    }

    private static void copyFolder(String folder, Path target) throws IOException {
        String root = "static/js/";
        Resource[] files = new PathMatchingResourcePatternResolver().getResources("classpath:" + root + folder + "**/*.js");
        if (files.length == 0) {
            throw new IOException("no scripts in " + root + folder);
        }
        for (Resource file : files) {
            String address = file.getURL().toString();
            String relative = address.substring(address.lastIndexOf(root) + root.length());
            copyResource(file, target.resolve(relative));
        }
    }

    private static void copyResource(Resource resource, Path target) throws IOException {
        Files.createDirectories(target.getParent());
        try (InputStream in = resource.getInputStream()) {
            Files.copy(in, target);
        }
    }
}
