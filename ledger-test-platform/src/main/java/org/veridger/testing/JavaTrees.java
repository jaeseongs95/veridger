// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.Trees;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Java sources as the parser of the compiler reads them. A rule that looks at the tree sees the code alone: a comment, the text of a
 * literal, a line break or an annotation in between makes no difference to it.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class JavaTrees {

    /** One parsed file, with the positions of what its tree holds. */
    record Source(Path file, CompilationUnitTree tree, SourcePositions positions) {

        /** The line on which a part of the tree begins. */
        long line(Tree part) {
            return tree.getLineMap().getLineNumber(positions.getStartPosition(tree, part));
        }
    }

    /** The files, parsed and not compiled. One that is no Java is an error and not a file without findings. */
    static List<Source> parse(List<Path> files) {
        if (files.isEmpty()) {
            return List.of();
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> messages = new DiagnosticCollector<>();
        try (var manager = compiler.getStandardFileManager(messages, null, StandardCharsets.UTF_8)) {
            JavacTask task = (JavacTask) compiler.getTask(null, manager, messages, List.of("-proc:none"), null,
                    manager.getJavaFileObjectsFromPaths(files));
            SourcePositions positions = Trees.instance(task).getSourcePositions();
            List<Source> sources = new ArrayList<>();
            for (CompilationUnitTree tree : task.parse()) {
                sources.add(new Source(manager.asPath(tree.getSourceFile()), tree, positions));
            }
            List<String> errors = messages.getDiagnostics().stream().filter(message -> message.getKind() == Diagnostic.Kind.ERROR)
                    .map(Object::toString).toList();
            if (!errors.isEmpty()) {
                throw new IllegalArgumentException("sources that cannot be parsed: " + errors);
            }
            return sources;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
