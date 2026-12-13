// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.AccessMode;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.spi.FileSystemProvider;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Boundary tests for {@link PathGuards} ancestor checks and {@link FileKind} fallback behavior when file stores fail or
 * no ancestor path exists.
 */
class FilesGuardsAndKindBoundaryTest {

    @Test
    @DisplayName("PathGuards.requireNoLinkAncestors accepts root paths and missing ancestors, and rejects file ancestors")
    void requireNoLinkAncestorsHandlesRootMissingAndNonDirectoryAncestors(@TempDir Path tempDir) throws IOException {
        Path root = tempDir.toAbsolutePath().normalize().getRoot();
        assertThat(root).isNotNull();
        // Root path has getParent() == null and returns without error
        PathGuards.requireNoLinkAncestors(root);

        // Missing nested ancestors are permitted because no link exists yet
        PathGuards.requireNoLinkAncestors(tempDir.resolve("not-yet-created").resolve("leaf.txt"));

        // Existing regular file used as an ancestor directory is refused
        Path file = Files.writeString(tempDir.resolve("plain-file"), "data");
        assertThatThrownBy(() -> PathGuards.requireNoLinkAncestors(file.resolve("child.txt")))
                .isInstanceOf(FileSystemException.class)
                .hasMessageContaining("not a directory");

        // Relative-like parent with getRoot() == null exercises the rootless path step branch
        StubFileSystem rootlessFs = new StubFileSystem(Set.of("basic", "posix"), false, false);
        Path rootlessLeaf = rootlessFs.rootlessPath(List.of("dir", "leaf"));
        PathGuards.requireNoLinkAncestors(rootlessLeaf);
    }

    @Test
    @DisplayName("FileKind.of(Path) falls back to FileSystem views when getFileStore throws IOException or no ancestor exists")
    void fileKindFallsBackOnStoreIoExceptionAndMissingAllAncestors() {
        StubFileSystem failingStoreFs = new StubFileSystem(Set.of("basic", "posix"), true, true);
        Path existingPath = failingStoreFs.rootedPath(List.of("var", "data"));
        assertThat(FileKind.of(existingPath)).isEqualTo(FileKind.POSIX);

        StubFileSystem emptyFs = new StubFileSystem(Set.of("basic", "acl"), false, false);
        Path completelyMissing = emptyFs.rootedPath(List.of("ghost", "file"));
        assertThat(FileKind.of(completelyMissing)).isEqualTo(FileKind.ACL);
    }

    private static final class StubFileSystem extends FileSystem {

        private final Set<String> views;
        private final boolean exists;
        private final boolean failGetFileStore;
        private final FileSystemProvider provider = new StubProvider();

        StubFileSystem(Set<String> views, boolean exists, boolean failGetFileStore) {
            this.views = views;
            this.exists = exists;
            this.failGetFileStore = failGetFileStore;
        }

        Path rootedPath(List<String> segments) {
            return makePath(true, segments);
        }

        Path rootlessPath(List<String> segments) {
            return makePath(false, segments);
        }

        private Path makePath(boolean rooted, List<String> segments) {
            return (Path) Proxy.newProxyInstance(Path.class.getClassLoader(), new Class<?>[] {Path.class},
                    (proxy, method, args) -> {
                        String name = method.getName();
                        if ("getFileSystem".equals(name)) {
                            return this;
                        }
                        if ("toAbsolutePath".equals(name) || "normalize".equals(name)) {
                            return proxy;
                        }
                        if ("getRoot".equals(name)) {
                            return rooted ? makePath(true, List.of()) : null;
                        }
                        if ("getParent".equals(name)) {
                            if (segments.isEmpty()) {
                                return null;
                            }
                            if (!rooted && segments.size() == 1) {
                                return null;
                            }
                            return makePath(rooted, segments.subList(0, segments.size() - 1));
                        }
                        if ("getNameCount".equals(name)) {
                            return segments.size();
                        }
                        if ("getName".equals(name)) {
                            int index = (Integer) args[0];
                            return makePath(false, List.of(segments.get(index)));
                        }
                        if ("resolve".equals(name)) {
                            Path other = (Path) args[0];
                            String otherStr = other.toString();
                            List<String> combined = new java.util.ArrayList<>(segments);
                            combined.add(otherStr);
                            return makePath(rooted, combined);
                        }
                        if ("toString".equals(name)) {
                            return (rooted ? "/" : "") + String.join("/", segments);
                        }
                        if ("equals".equals(name)) {
                            return args[0] != null && proxy.toString().equals(args[0].toString());
                        }
                        if ("hashCode".equals(name)) {
                            return proxy.toString().hashCode();
                        }
                        throw new UnsupportedOperationException(name);
                    });
        }

        @Override
        public FileSystemProvider provider() {
            return provider;
        }

        @Override
        public void close() {
            // no-op
        }

        @Override
        public boolean isOpen() {
            return true;
        }

        @Override
        public boolean isReadOnly() {
            return false;
        }

        @Override
        public String getSeparator() {
            return "/";
        }

        @Override
        public Iterable<Path> getRootDirectories() {
            return List.of();
        }

        @Override
        public Iterable<FileStore> getFileStores() {
            return List.of();
        }

        @Override
        public Set<String> supportedFileAttributeViews() {
            return views;
        }

        @Override
        public Path getPath(String first, String... more) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PathMatcher getPathMatcher(String syntaxAndPattern) {
            throw new UnsupportedOperationException();
        }

        @Override
        public UserPrincipalLookupService getUserPrincipalLookupService() {
            throw new UnsupportedOperationException();
        }

        @Override
        public WatchService newWatchService() {
            throw new UnsupportedOperationException();
        }

        private final class StubProvider extends FileSystemProvider {

            @Override
            public String getScheme() {
                return "stub";
            }

            @Override
            public FileSystem newFileSystem(URI uri, Map<String, ?> env) {
                throw new UnsupportedOperationException();
            }

            @Override
            public FileSystem getFileSystem(URI uri) {
                return StubFileSystem.this;
            }

            @Override
            public Path getPath(URI uri) {
                throw new UnsupportedOperationException();
            }

            @Override
            public SeekableByteChannel newByteChannel(Path path, Set<? extends OpenOption> options,
                    FileAttribute<?>... attrs) {
                throw new UnsupportedOperationException();
            }

            @Override
            public DirectoryStream<Path> newDirectoryStream(Path dir, DirectoryStream.Filter<? super Path> filter) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void createDirectory(Path dir, FileAttribute<?>... attrs) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void delete(Path path) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void copy(Path source, Path target, CopyOption... options) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void move(Path source, Path target, CopyOption... options) {
                throw new UnsupportedOperationException();
            }

            @Override
            public boolean isSameFile(Path path, Path path2) {
                return path.equals(path2);
            }

            @Override
            public boolean isHidden(Path path) {
                return false;
            }

            @Override
            public FileStore getFileStore(Path path) throws IOException {
                if (failGetFileStore) {
                    throw new IOException("store unavailable");
                }
                throw new UnsupportedOperationException();
            }

            @Override
            public void checkAccess(Path path, AccessMode... modes) throws IOException {
                if (!exists) {
                    throw new NoSuchFileException(path.toString());
                }
            }

            @Override
            public <V extends FileAttributeView> V getFileAttributeView(Path path, Class<V> type,
                    LinkOption... options) {
                return null;
            }

            @Override
            public <A extends BasicFileAttributes> A readAttributes(Path path, Class<A> type, LinkOption... options)
                    throws IOException {
                throw new NoSuchFileException(path.toString());
            }

            @Override
            public Map<String, Object> readAttributes(Path path, String attributes, LinkOption... options) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void setAttribute(Path path, String attribute, Object value, LinkOption... options) {
                throw new UnsupportedOperationException();
            }
        }
    }
}
