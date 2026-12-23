// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.AccessMode;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.spi.FileSystemProvider;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * Boundary tests for {@link HostDefaults} layout detection across ProgramData env property and filesystem directory
 * combinations without OS-name sniffing.
 */
@VeridgerKind("UNIT")
class HostDefaultsBoundaryTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6302")
    @Test
    @DisplayName("HostDefaults picks Windows placeholders when ProgramData property is non-blank")
    void picksWindowsWhenProgramDataEnvPresent() {
        FileSystem fs = new LayoutFileSystem(Set.of());
        Map<String, Object> placeholders = HostDefaults.settingsPlaceholders(fs, "C:\\ProgramData");
        assertThat(placeholders)
                .containsEntry(HostDefaults.SETTINGS_PREFIX, "C:/ProgramData/")
                .containsEntry(HostDefaults.SETTINGS_SUFFIX, "/etc");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6303")
    @Test
    @DisplayName("HostDefaults inspects filesystem layout when ProgramData is null or blank")
    void inspectsFilesystemWhenProgramDataAbsentOrBlank() {
        // Case 1: Windows ProgramData root exists and /etc does not -> Windows layout
        FileSystem windowsOnlyFs = new LayoutFileSystem(Set.of(DeployLayout.WINDOWS_HOME_ROOT));
        assertThat(HostDefaults.settingsPlaceholders(windowsOnlyFs, null))
                .containsEntry(HostDefaults.SETTINGS_PREFIX, "C:/ProgramData/")
                .containsEntry(HostDefaults.SETTINGS_SUFFIX, "/etc");

        // Case 2: Both ProgramData root and /etc exist -> POSIX layout
        FileSystem bothPresentFs = new LayoutFileSystem(Set.of(DeployLayout.WINDOWS_HOME_ROOT, "/etc"));
        assertThat(HostDefaults.settingsPlaceholders(bothPresentFs, "   "))
                .containsEntry(HostDefaults.SETTINGS_PREFIX, "/etc/")
                .containsEntry(HostDefaults.SETTINGS_SUFFIX, "");

        // Case 3: Only /etc exists -> POSIX layout
        FileSystem posixOnlyFs = new LayoutFileSystem(Set.of("/etc"));
        assertThat(HostDefaults.settingsPlaceholders(posixOnlyFs, ""))
                .containsEntry(HostDefaults.SETTINGS_PREFIX, "/etc/")
                .containsEntry(HostDefaults.SETTINGS_SUFFIX, "");
    }

    private static final class LayoutFileSystem extends FileSystem {

        private final Set<String> directories;
        private final FileSystemProvider provider = new LayoutProvider();

        LayoutFileSystem(Set<String> directories) {
            this.directories = directories;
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
            return true;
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
            return Set.of("basic");
        }

        @Override
        public Path getPath(String first, String... more) {
            String full = more.length == 0 ? first : first + "/" + String.join("/", more);
            return (Path) Proxy.newProxyInstance(Path.class.getClassLoader(), new Class<?>[] {Path.class},
                    (_, method, args) -> {
                        String name = method.getName();
                        Map<String, java.util.function.Supplier<Object>> handlers = Map.of(
                                "getFileSystem", () -> this,
                                "toString", () -> full,
                                "equals", () -> args[0] != null && full.equals(args[0].toString()),
                                "hashCode", full::hashCode);
                        java.util.function.Supplier<Object> handler = handlers.get(name);
                        if (handler != null) {
                            return handler.get();
                        }
                        throw new UnsupportedOperationException(name);
                    });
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

        private final class LayoutProvider extends FileSystemProvider {

            @Override
            public String getScheme() {
                return "layout";
            }

            @Override
            public FileSystem newFileSystem(URI uri, Map<String, ?> env) {
                throw new UnsupportedOperationException();
            }

            @Override
            public FileSystem getFileSystem(URI uri) {
                return LayoutFileSystem.this;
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
            public FileStore getFileStore(Path path) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void checkAccess(Path path, AccessMode... modes) throws IOException {
                if (!directories.contains(path.toString())) {
                    throw new NoSuchFileException(path.toString());
                }
            }

            @Override
            public <V extends FileAttributeView> @Nullable V getFileAttributeView(Path path, Class<V> type,
                    LinkOption... options) {
                return null;
            }

            @Override
            public <A extends BasicFileAttributes> A readAttributes(Path path, Class<A> type, LinkOption... options)
                    throws IOException {
                if (!directories.contains(path.toString())) {
                    throw new NoSuchFileException(path.toString());
                }
                BasicFileAttributes dirAttrs = new BasicFileAttributes() {
                    @Override
                    public FileTime lastModifiedTime() {
                        return FileTime.from(Instant.EPOCH);
                    }

                    @Override
                    public FileTime lastAccessTime() {
                        return FileTime.from(Instant.EPOCH);
                    }

                    @Override
                    public FileTime creationTime() {
                        return FileTime.from(Instant.EPOCH);
                    }

                    @Override
                    public boolean isRegularFile() {
                        return false;
                    }

                    @Override
                    public boolean isDirectory() {
                        return true;
                    }

                    @Override
                    public boolean isSymbolicLink() {
                        return false;
                    }

                    @Override
                    public boolean isOther() {
                        return false;
                    }

                    @Override
                    public long size() {
                        return 0;
                    }

                    @Override
                    public Object fileKey() {
                        return path.toString();
                    }
                };
                return type.cast(dirAttrs);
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
