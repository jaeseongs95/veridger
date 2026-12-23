// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.fileguard.samples;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.DosFileAttributeView;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.function.Function;
import java.util.stream.Stream;

/** Sample of the guard test: names the view of each kind of file system as the argument of getFileAttributeView. */
public final class NamesTheViews implements Function<Path, Stream<String>> {

    @Override
    public Stream<String> apply(Path path) {
        return Stream.of(PosixFileAttributeView.class, AclFileAttributeView.class, DosFileAttributeView.class)
                .flatMap(kind -> Stream.ofNullable(Files.getFileAttributeView(path, kind))).map(FileAttributeView::name);
    }
}
