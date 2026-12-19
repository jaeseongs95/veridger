// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.springframework.core.io.ClassPathResource;

/** The scripts and style sheets of the application, laid out next to a page that a test opens from the disk. */
public final class StaticAssets {

    private StaticAssets() {
    }

    /** Copies {@code scripts} (of {@code static/js}) into {@code js} and {@code styles} (of {@code static/css}) into {@code css} of {@code dir}. */
    public static void copy(Path dir, List<String> scripts, List<String> styles) throws IOException {
        Files.createDirectories(dir.resolve("js"));
        Files.createDirectories(dir.resolve("css"));
        for (String script : scripts) {
            copyResource("static/js/" + script, dir.resolve("js").resolve(script));
        }
        for (String style : styles) {
            copyResource("static/css/" + style, dir.resolve("css").resolve(style));
        }
    }

    /** {@code html} with the addresses of its scripts and style sheets relative to the directory of the page. */
    public static String relative(String html) {
        return html.replace("=\"/js/", "=\"js/").replace("=\"/css/", "=\"css/");
    }

    private static void copyResource(String resource, Path target) throws IOException {
        Files.createDirectories(target.getParent());
        try (InputStream in = new ClassPathResource(resource).getInputStream()) {
            Files.copy(in, target);
        }
    }
}
