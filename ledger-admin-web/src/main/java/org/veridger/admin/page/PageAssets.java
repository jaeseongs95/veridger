// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.page;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.veridger.domain.value.Sha256;
import tools.jackson.databind.json.JsonMapper;

/**
 * The scripts and the style sheets that a page loads, as the manifest of the frontend build names them. Their names carry a
 * hash of their content, so a browser never mixes the files of two builds.
 */
@Component
public final class PageAssets {

    /** Where the scripts, the styles and the fonts of the pages are; everyone may read them, signed in or not. */
    public static final String FOLDER = "/app/";

    private final FrontendManifest files;
    private final String version;

    PageAssets(JsonMapper json) {
        byte[] manifest = read(new ClassPathResource("static/app/manifest.json"));
        this.files = new FrontendManifest(json.readTree(manifest));
        this.version = Sha256.ofBytes(manifest).hex();
    }

    private static byte[] read(ClassPathResource manifest) {
        try (InputStream in = manifest.getInputStream()) {
            return in.readAllBytes();
        } catch (IOException missing) {
            throw new UncheckedIOException("the frontend was not built into this program", missing);
        }
    }

    /** What names this build of the frontend: a page of another build has to be loaded anew. */
    String version() {
        return version;
    }

    /**
     * The document that starts the page {@code data} (its JSON) in the browser. It names every script that the page {@code page}
     * needs on the device {@code device} in the language of {@code locale}, so the browser fetches them all at once.
     */
    String document(Locale locale, String title, String data, String page, String device) {
        FrontendManifest.Links links = files.links(page, device, locale.getLanguage());
        StringBuilder html = new StringBuilder(data.length() + 4096);
        html.append("<!DOCTYPE html>\n<html lang=\"").append(locale.toLanguageTag()).append("\">\n<head>\n<meta charset=\"")
                .append(StandardCharsets.UTF_8.name()).append("\">\n")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, viewport-fit=cover\">\n")
                .append("<meta name=\"color-scheme\" content=\"light dark\">\n<title>").append(title).append("</title>\n")
                .append("<link rel=\"icon\" href=\"/favicon.svg\" type=\"image/svg+xml\">\n")
                .append("<script src=\"/app/theme-init.js\"></script>\n");
        links.styles().forEach(style -> html.append("<link rel=\"stylesheet\" href=\"").append(style).append("\">\n"));
        // asked for before the first text is drawn, so that the page is laid out once; a font is always fetched as from another origin
        files.fonts(locale.getLanguage()).forEach(font -> html.append("<link rel=\"preload\" href=\"").append(font)
                .append("\" as=\"font\" type=\"font/woff2\" crossorigin>\n"));
        // "<" is the only character that could end the script element or start a comment in it
        html.append("<script type=\"module\" src=\"").append(files.script()).append("\"></script>\n");
        links.modules().forEach(module -> html.append("<link rel=\"modulepreload\" href=\"").append(module).append("\">\n"));
        return html.append("</head>\n<body>\n")
                .append("<script data-page=\"app\" type=\"application/json\">").append(data.replace("<", "\\u003c"))
                .append("</script>\n<div id=\"app\"></div>\n</body>\n</html>\n").toString();
    }
}
