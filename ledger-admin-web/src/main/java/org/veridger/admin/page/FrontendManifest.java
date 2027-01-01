// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.page;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;

/**
 * The manifest of the frontend build: the files that the entry script, the kit of a device, the texts of a language and a page
 * need. What each chunk needs is worked out once, so a request only joins the lists of four of them.
 */
final class FrontendManifest {

    private static final String ENTRY = "src/main.tsx";

    /** A chunk with all that it imports at once; what it only imports when asked ({@code dynamicImports}) is not among them. */
    private record Chunks(List<String> scripts, List<String> styles) {
    }

    private static final Chunks NONE = new Chunks(List.of(), List.of());

    /** What a document links beside the entry script, each file once. */
    record Links(List<String> styles, List<String> modules) {
    }

    /** The part of the font that holds the Latin letters and the digits, which every page shows. */
    private static final String LATIN_PART = "subset.91.woff2";
    /**
     * The parts that hold the most frequent Hangul syllables, which the Korean texts of every page need. The package numbers its
     * parts up to the most frequent one; the browser fetches the others where a text needs them.
     */
    private static final List<String> HANGUL_PARTS = List.of("subset.90.woff2", "subset.89.woff2", "subset.88.woff2");

    private final String script;
    private final List<String> latin;
    private final List<String> hangul;
    private final Map<String, Chunks> chunks;

    FrontendManifest(JsonNode manifest) {
        this.script = PageAssets.FOLDER + manifest.path(ENTRY).path("file").asString();
        Map<String, Chunks> all = new LinkedHashMap<>();
        manifest.properties().forEach(chunk -> all.put(chunk.getKey(), chunksOf(manifest, chunk.getKey())));
        this.chunks = Map.copyOf(all);
        this.latin = fonts(manifest, List.of(LATIN_PART));
        this.hangul = fonts(manifest, HANGUL_PARTS);
    }

    private static List<String> fonts(JsonNode manifest, List<String> names) {
        return names.stream().flatMap(name -> manifest.properties().stream().filter(file -> file.getKey().endsWith(name)))
                .map(file -> PageAssets.FOLDER + file.getValue().path("file").asString()).toList();
    }

    /** The parts of the font that every page shows in a language. */
    List<String> fonts(String language) {
        return "ko".equals(language) ? Stream.concat(latin.stream(), hangul.stream()).toList() : latin;
    }

    /** The entry script. */
    String script() {
        return script;
    }

    /**
     * What the page {@code page} needs on a device in a language, named as src/start.tsx and src/pages/resolve.ts load it. A page,
     * device or language that the build lacks adds nothing.
     */
    Links links(String page, String device, String language) {
        String own = "src/pages/" + device + "/" + page + ".tsx";
        List<Chunks> needed = Stream.of(ENTRY, "src/devices/" + device + "/kit.tsx", "virtual:messages/" + language,
                        chunks.containsKey(own) ? own : "src/pages/shared/" + page + ".tsx")
                .map(key -> chunks.getOrDefault(key, NONE)).toList();
        return new Links(needed.stream().flatMap(chunk -> chunk.styles().stream()).distinct().toList(),
                needed.stream().flatMap(chunk -> chunk.scripts().stream()).distinct()
                        .filter(file -> !Objects.equals(file, script)).toList());
    }

    private static Chunks chunksOf(JsonNode manifest, String key) {
        Set<String> scripts = new LinkedHashSet<>();
        Set<String> styles = new LinkedHashSet<>();
        collect(manifest, key, new HashSet<>(), scripts, styles);
        return new Chunks(List.copyOf(scripts), List.copyOf(styles));
    }

    private static void collect(JsonNode manifest, String key, Set<String> seen, Set<String> scripts, Set<String> styles) {
        if (!seen.add(key)) {
            return;
        }
        JsonNode chunk = manifest.path(key);
        scripts.add(PageAssets.FOLDER + chunk.path("file").asString());
        chunk.path("css").forEach(file -> styles.add(PageAssets.FOLDER + file.asString()));
        chunk.path("imports").forEach(imported -> collect(manifest, imported.asString(), seen, scripts, styles));
    }
}
