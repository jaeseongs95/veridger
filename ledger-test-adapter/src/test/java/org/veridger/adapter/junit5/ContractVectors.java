// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The shared contract vectors of the manifest ({@code adapters/contract/manifest-vectors.json}), a test resource. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ContractVectors {

    /** The vectors under {@code name}. */
    static JsonNode of(String name) throws IOException {
        try (InputStream in = ContractVectors.class.getResourceAsStream("/manifest-vectors.json")) {
            return JsonMapper.builder().build().readTree(Objects.requireNonNull(in, "manifest-vectors.json")).required(name);
        }
    }

    /** A text of the vectors: as it stands, or made of {@code before}, {@code repeat} times {@code count} and {@code then}. */
    static @Nullable String textOrNull(JsonNode node) {
        if (node.isNull()) {
            return null;
        }
        if (node.isString()) {
            return node.asString();
        }
        return node.path("before").asString("") + node.required("repeat").asString().repeat(node.required("count").asInt())
                + node.path("then").asString("");
    }

    static String text(JsonNode node) {
        return Objects.requireNonNull(textOrNull(node), "a text of the vectors");
    }

    static List<String> texts(JsonNode array) {
        List<String> texts = new ArrayList<>();
        array.forEach(item -> texts.add(text(item)));
        return texts;
    }

    /** The tests that an entry of {@code linkedCases} stands for. */
    static List<TestEntry> linkedTests(JsonNode entry) {
        List<TestEntry> tests = new ArrayList<>();
        int number = 0;
        for (JsonNode group : entry.required("groups")) {
            for (int i = 0; i < group.required("tests").asInt(); i++) {
                List<String> caseIds = new ArrayList<>();
                for (int each = 0; each < group.required("caseIdsEach").asInt(); each++) {
                    caseIds.add("SHOP-TC-UNIT-%06d".formatted(++number));
                }
                tests.add(new TestEntry("test " + tests.size(), "UNIT", caseIds, null, null, false));
            }
        }
        return tests;
    }

    /**
     * Writes the source files of a vector below {@code root}, compiles them and answers the loader of their classes, which
     * stand in {@link #classesOf}.
     */
    static URLClassLoader compile(JsonNode files, Path root) throws IOException {
        List<Path> sources = new ArrayList<>();
        for (JsonNode file : files) {
            Path source = root.resolve(file.required("path").asString());
            Files.createDirectories(source.getParent());
            sources.add(Files.writeString(source, file.required("source").asString(), StandardCharsets.UTF_8));
        }
        Path classes = Files.createDirectories(classesOf(root));
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        try (StandardJavaFileManager manager = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            List<String> options = List.of("-proc:none", "-d", classes.toString(), "-cp", System.getProperty("java.class.path"));
            assertThat(compiler.getTask(null, manager, null, options, null, manager.getJavaFileObjectsFromPaths(sources)).call())
                    .as("the sources of the vector compile").isTrue();
        }
        return new URLClassLoader(new URL[] { classes.toUri().toURL() }, ContractVectors.class.getClassLoader());
    }

    static Path classesOf(Path root) {
        return root.resolve("classes");
    }
}
