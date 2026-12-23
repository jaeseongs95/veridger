// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessMode;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.StandardCopyOption;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.spi.FileSystemProvider;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.FileProtection;
import org.veridger.files.ProcessAccount;

/** Error-recovery and race-branch regression tests for {@link OwnerOnlyFiles}. */
@VeridgerKind("UNIT")
class OwnerOnlyFilesErrorTest {

    @TempDir
    Path root;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2404")
    @Test
    @DisplayName("Concurrent regular file creation during createDirectories rethrows FileAlreadyExistsException")
    void createDirectoriesRethrowsWhenConcurrentRaceCreatesRegularFile() {
        Path realTarget = root.resolve("raced-file");
        FaultConfig faults = new FaultConfig();
        faults.createDirectoryAsFileRace = true;
        FaultFileSystem fs = new FaultFileSystem(FileSystems.getDefault(), faults);
        OwnerOnlyFiles ownerFiles = new OwnerOnlyFiles(new FileProtection.Unprotected());

        assertThatThrownBy(() -> ownerFiles.createDirectories(fs.wrap(realTarget)))
                .isInstanceOf(FileAlreadyExistsException.class);
        assertThat(realTarget).isRegularFile();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2400")
    @Test
    @DisplayName("Concurrent directory creation during createDirectories succeeds without error")
    void createDirectoriesSucceedsWhenConcurrentRaceCreatesDirectory() throws IOException {
        Path realTarget = root.resolve("raced-dir");
        FaultConfig faults = new FaultConfig();
        faults.createDirectoryAsDirRace = true;
        FaultFileSystem fs = new FaultFileSystem(FileSystems.getDefault(), faults);
        OwnerOnlyFiles ownerFiles = new OwnerOnlyFiles(new FileProtection.Unprotected());

        ownerFiles.createDirectories(fs.wrap(realTarget));
        assertThat(realTarget).isDirectory();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2401")
    @Test
    @DisplayName("Concurrent file creation during createIfMissing is absorbed cleanly")
    void createIfMissingAbsorbsConcurrentFileAlreadyExists() throws IOException {
        Path realTarget = root.resolve("raced-log");
        FaultConfig faults = new FaultConfig();
        faults.newFileChannelThrowsAlreadyExists = true;
        FaultFileSystem fs = new FaultFileSystem(FileSystems.getDefault(), faults);
        OwnerOnlyFiles ownerFiles = new OwnerOnlyFiles(new FileProtection.Unprotected());

        assertThat(ownerFiles.createIfMissing(fs.wrap(realTarget))).as("the other process made it").isFalse();
        assertThat(realTarget).isRegularFile();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2402")
    @Test
    @DisplayName("writeNew deletes partial file when write fails and records suppressed exception if cleanup delete also fails")
    void writeNewCleansUpOnWriteFailureAndRecordsSuppressedDeleteFailure() {
        Path realClean = root.resolve("write-fail-clean");
        FaultConfig cleanFaults = new FaultConfig();
        cleanFaults.failChannelWrite = true;
        FaultFileSystem cleanFs = new FaultFileSystem(FileSystems.getDefault(), cleanFaults);
        OwnerOnlyFiles ownerFiles = new OwnerOnlyFiles(new FileProtection.Unprotected());

        assertThatThrownBy(() -> ownerFiles.writeNew(cleanFs.wrap(realClean), "payload".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("simulated write failure")
                .satisfies(failure -> assertThat(failure.getSuppressed()).isEmpty());
        assertThat(realClean).doesNotExist();

        Path realSuppressed = root.resolve("write-fail-suppressed");
        FaultConfig suppressedFaults = new FaultConfig();
        suppressedFaults.failChannelWrite = true;
        suppressedFaults.failDelete = true;
        FaultFileSystem suppressedFs = new FaultFileSystem(FileSystems.getDefault(), suppressedFaults);

        assertThatThrownBy(() -> ownerFiles.writeNew(
                suppressedFs.wrap(realSuppressed), "payload".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("simulated write failure")
                .satisfies(failure -> assertThat(failure.getSuppressed())
                        .hasSize(1)
                        .allSatisfy(suppressed -> assertThat(suppressed)
                                .isInstanceOf(IOException.class)
                                .hasMessageContaining("simulated delete failure")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2403")
    @Test
    @DisplayName("openLockFile closes and deletes the created channel when protection verification fails, recording suppressed close and delete failures")
    void openLockFileClosesAndDeletesWhenSettleFails() throws IOException {
        OwnerOnlyFiles hostProtection = OwnerOnlyFiles.forFolder(
                root, ProcessAccount.name().orElse(""));
        if (hostProtection.protection() instanceof FileProtection.Unprotected) {
            return;
        }

        Path backingOne = root.resolve("backing-one");
        Path phantomOne = root.resolve("phantom-one.lock");
        FaultConfig cleanCloseFaults = new FaultConfig();
        cleanCloseFaults.redirectChannelTo = backingOne;
        FaultFileSystem fsOne = new FaultFileSystem(FileSystems.getDefault(), cleanCloseFaults);

        assertThatThrownBy(() -> openAndClose(hostProtection, fsOne.wrap(phantomOne)))
                .isInstanceOf(NoSuchFileException.class)
                .satisfies(failure -> assertThat(failure.getSuppressed()).isEmpty());
        assertThat(cleanCloseFaults.channelClosed).isTrue();
        assertThat(phantomOne).doesNotExist();

        Path backingTwo = root.resolve("backing-two");
        Path phantomTwo = root.resolve("phantom-two.lock");
        FaultConfig failingCleanupFaults = new FaultConfig();
        failingCleanupFaults.redirectChannelTo = backingTwo;
        failingCleanupFaults.failChannelClose = true;
        failingCleanupFaults.failDelete = true;
        FaultFileSystem fsTwo = new FaultFileSystem(FileSystems.getDefault(), failingCleanupFaults);

        assertThatThrownBy(() -> openAndClose(hostProtection, fsTwo.wrap(phantomTwo)))
                .isInstanceOf(NoSuchFileException.class)
                .satisfies(failure -> {
                    assertThat(failure.getSuppressed()).hasSize(2);
                    assertThat(failure.getSuppressed()[0]).hasMessageContaining("simulated close failure");
                    assertThat(failure.getSuppressed()[1]).hasMessageContaining("simulated delete failure");
                });
    }

    /** Opens the lock file and closes it again; the cases expect the open to fail, so a lock file that opens fails them. */
    private static void openAndClose(OwnerOnlyFiles files, Path lockFile) throws IOException {
        try (FileChannel _ = files.openLockFile(lockFile)) {
            fail("the lock file %s opened", lockFile);
        }
    }

    static final class FaultConfig {
        boolean createDirectoryAsFileRace;
        boolean createDirectoryAsDirRace;
        boolean newFileChannelThrowsAlreadyExists;
        boolean failChannelWrite;
        boolean failChannelClose;
        boolean failDelete;
        boolean simulateConcurrentMoveRace;
        /** The file a new channel opens instead of the asked one; none opens the asked file. */
        @Nullable Path redirectChannelTo;
        Predicate<Path> reportSymbolicLink = _ -> false;
        Predicate<Path> reportOther = _ -> false;
        Predicate<Path> reportMissingOnReadAttributes = _ -> false;
        final AtomicBoolean channelClosed = new AtomicBoolean();
    }

    static final class FaultFileSystem extends FileSystem {
        private final FileSystem delegate;
        private final FaultProvider provider;

        FaultFileSystem(FileSystem delegate, FaultConfig faults) {
            this.delegate = delegate;
            this.provider = new FaultProvider(delegate.provider(), this, faults);
        }

        Path wrap(Path realPath) {
            return new FaultPath(this, realPath);
        }

        @Override
        public FileSystemProvider provider() {
            return provider;
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }

        @Override
        public boolean isOpen() {
            return delegate.isOpen();
        }

        @Override
        public boolean isReadOnly() {
            return delegate.isReadOnly();
        }

        @Override
        public String getSeparator() {
            return delegate.getSeparator();
        }

        @Override
        public Iterable<Path> getRootDirectories() {
            return delegate.getRootDirectories();
        }

        @Override
        public Iterable<FileStore> getFileStores() {
            return delegate.getFileStores();
        }

        @Override
        public Set<String> supportedFileAttributeViews() {
            return delegate.supportedFileAttributeViews();
        }

        @Override
        public Path getPath(String first, String... more) {
            return wrap(delegate.getPath(first, more));
        }

        @Override
        public PathMatcher getPathMatcher(String syntaxAndPattern) {
            return delegate.getPathMatcher(syntaxAndPattern);
        }

        @Override
        public UserPrincipalLookupService getUserPrincipalLookupService() {
            return delegate.getUserPrincipalLookupService();
        }

        @Override
        public WatchService newWatchService() throws IOException {
            return delegate.newWatchService();
        }
    }

    private static final class FaultProvider extends FileSystemProvider {
        private final FileSystemProvider delegate;
        private final FaultFileSystem fs;
        private final FaultConfig faults;

        FaultProvider(FileSystemProvider delegate, FaultFileSystem fs, FaultConfig faults) {
            this.delegate = delegate;
            this.fs = fs;
            this.faults = faults;
        }

        private static Path unwrap(Path path) {
            return path instanceof FaultPath fp ? fp.delegate : path;
        }

        @Override
        public String getScheme() {
            return delegate.getScheme();
        }

        @Override
        public FileSystem newFileSystem(URI uri, Map<String, ?> env) throws IOException {
            return delegate.newFileSystem(uri, env);
        }

        @Override
        public FileSystem getFileSystem(URI uri) {
            return fs;
        }

        @Override
        public Path getPath(URI uri) {
            return fs.wrap(delegate.getPath(uri));
        }

        @Override
        public FileChannel newFileChannel(Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs)
                throws IOException {
            Path real = unwrap(path);
            if (faults.newFileChannelThrowsAlreadyExists) {
                Files.writeString(real, "", StandardCharsets.UTF_8);
                throw new FileAlreadyExistsException(real.toString());
            }
            Path redirect = faults.redirectChannelTo;
            Path openTarget = redirect != null ? redirect : real;
            FileChannel inner = delegate.newFileChannel(openTarget, options, attrs);
            return new FaultFileChannel(inner, faults);
        }

        @Override
        public SeekableByteChannel newByteChannel(Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs)
                throws IOException {
            return delegate.newByteChannel(unwrap(path), options, attrs);
        }

        @Override
        public DirectoryStream<Path> newDirectoryStream(Path dir, DirectoryStream.Filter<? super Path> filter)
                throws IOException {
            return new FaultDirectoryStream(
                    delegate.newDirectoryStream(unwrap(dir), entry -> filter.accept(fs.wrap(entry))), fs);
        }

        @Override
        public void createDirectory(Path dir, FileAttribute<?>... attrs) throws IOException {
            Path real = unwrap(dir);
            if (faults.createDirectoryAsFileRace) {
                Files.writeString(real, "intruder", StandardCharsets.UTF_8);
                throw new FileAlreadyExistsException(real.toString());
            }
            if (faults.createDirectoryAsDirRace) {
                Files.createDirectory(real);
                throw new FileAlreadyExistsException(real.toString());
            }
            delegate.createDirectory(real, attrs);
        }

        @Override
        public void delete(Path path) throws IOException {
            if (faults.failDelete) {
                throw new IOException("simulated delete failure");
            }
            delegate.delete(unwrap(path));
        }

        @Override
        public boolean deleteIfExists(Path path) throws IOException {
            if (faults.failDelete) {
                throw new IOException("simulated delete failure");
            }
            return delegate.deleteIfExists(unwrap(path));
        }

        @Override
        public void copy(Path source, Path target, CopyOption... options) throws IOException {
            delegate.copy(unwrap(source), unwrap(target), options);
        }

        @Override
        public void move(Path source, Path target, CopyOption... options) throws IOException {
            Path realSource = unwrap(source);
            Path realTarget = unwrap(target);
            if (faults.simulateConcurrentMoveRace) {
                Files.copy(realSource, realTarget, StandardCopyOption.REPLACE_EXISTING);
                throw new FileAlreadyExistsException(realTarget.toString());
            }
            delegate.move(realSource, realTarget, options);
        }

        @Override
        public boolean isSameFile(Path path, Path path2) throws IOException {
            return delegate.isSameFile(unwrap(path), unwrap(path2));
        }

        @Override
        public boolean isHidden(Path path) throws IOException {
            return delegate.isHidden(unwrap(path));
        }

        @Override
        public FileStore getFileStore(Path path) throws IOException {
            return delegate.getFileStore(unwrap(path));
        }

        @Override
        public void checkAccess(Path path, AccessMode... modes) throws IOException {
            delegate.checkAccess(unwrap(path), modes);
        }

        @Override
        public <V extends FileAttributeView> V getFileAttributeView(Path path, Class<V> type, LinkOption... options) {
            return delegate.getFileAttributeView(unwrap(path), type, options);
        }

        @Override
        public <A extends BasicFileAttributes> A readAttributes(Path path, Class<A> type, LinkOption... options)
                throws IOException {
            Path real = unwrap(path);
            if (faults.reportMissingOnReadAttributes.test(real)) {
                throw new NoSuchFileException(real.toString());
            }
            A attrs = delegate.readAttributes(real, type, options);
            if (type == BasicFileAttributes.class && faults.reportSymbolicLink.test(real)) {
                return type.cast(overrideKind(attrs, true, false));
            }
            if (type == BasicFileAttributes.class && faults.reportOther.test(real)) {
                return type.cast(overrideKind(attrs, false, true));
            }
            return attrs;
        }

        private static BasicFileAttributes overrideKind(BasicFileAttributes real, boolean symbolicLink, boolean other) {
            return new BasicFileAttributes() {
                @Override
                public java.nio.file.attribute.FileTime lastModifiedTime() {
                    return real.lastModifiedTime();
                }

                @Override
                public java.nio.file.attribute.FileTime lastAccessTime() {
                    return real.lastAccessTime();
                }

                @Override
                public java.nio.file.attribute.FileTime creationTime() {
                    return real.creationTime();
                }

                @Override
                public boolean isRegularFile() {
                    return false;
                }

                @Override
                public boolean isDirectory() {
                    return false;
                }

                @Override
                public boolean isSymbolicLink() {
                    return symbolicLink;
                }

                @Override
                public boolean isOther() {
                    return other;
                }

                @Override
                public long size() {
                    return real.size();
                }

                @Override
                public Object fileKey() {
                    return real.fileKey();
                }
            };
        }

        @Override
        public Map<String, Object> readAttributes(Path path, String attributes, LinkOption... options) throws IOException {
            return delegate.readAttributes(unwrap(path), attributes, options);
        }

        @Override
        public void setAttribute(Path path, String attribute, Object value, LinkOption... options) throws IOException {
            delegate.setAttribute(unwrap(path), attribute, value, options);
        }
    }

    /** The entries of a real directory as paths of the fault file system; closing it closes the real stream. */
    private record FaultDirectoryStream(DirectoryStream<Path> inner, FaultFileSystem fs) implements DirectoryStream<Path> {
        @Override
        public Iterator<Path> iterator() {
            Iterator<Path> it = inner.iterator();
            return new Iterator<>() {
                @Override
                public boolean hasNext() {
                    return it.hasNext();
                }

                @Override
                public Path next() {
                    return fs.wrap(it.next());
                }
            };
        }

        @Override
        public void close() throws IOException {
            inner.close();
        }
    }

    private record FaultPath(FaultFileSystem fs, Path delegate) implements Path {

        private static Path unwrap(Path other) {
            return other instanceof FaultPath fp ? fp.delegate : other;
        }

        @Override
        public FileSystem getFileSystem() {
            return fs;
        }

        @Override
        public boolean isAbsolute() {
            return delegate.isAbsolute();
        }

        @Override
        public Path getRoot() {
            return fs.wrap(delegate.getRoot());
        }

        @Override
        public Path getFileName() {
            return fs.wrap(delegate.getFileName());
        }

        @Override
        public Path getParent() {
            return fs.wrap(delegate.getParent());
        }

        @Override
        public int getNameCount() {
            return delegate.getNameCount();
        }

        @Override
        public Path getName(int index) {
            return fs.wrap(delegate.getName(index));
        }

        @Override
        public Path subpath(int beginIndex, int endIndex) {
            return fs.wrap(delegate.subpath(beginIndex, endIndex));
        }

        @Override
        public boolean startsWith(Path other) {
            return delegate.startsWith(unwrap(other));
        }

        @Override
        public boolean endsWith(Path other) {
            return delegate.endsWith(unwrap(other));
        }

        @Override
        public Path normalize() {
            return fs.wrap(delegate.normalize());
        }

        @Override
        public Path resolve(Path other) {
            return fs.wrap(delegate.resolve(unwrap(other)));
        }

        @Override
        public Path relativize(Path other) {
            return fs.wrap(delegate.relativize(unwrap(other)));
        }

        @Override
        public URI toUri() {
            return delegate.toUri();
        }

        @Override
        public Path toAbsolutePath() {
            return fs.wrap(delegate.toAbsolutePath());
        }

        @Override
        public Path toRealPath(LinkOption... options) throws IOException {
            return fs.wrap(delegate.toRealPath(options));
        }

        @Override
        public WatchKey register(WatchService watcher, WatchEvent.Kind<?>[] events, WatchEvent.Modifier... modifiers)
                throws IOException {
            return delegate.register(watcher, events, modifiers);
        }

        @Override
        public int compareTo(Path other) {
            return delegate.compareTo(unwrap(other));
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof FaultPath(FaultFileSystem thatFs, Path thatDelegate) && fs == thatFs
                    && delegate.equals(thatDelegate);
        }

        @Override
        public int hashCode() {
            return delegate.hashCode();
        }

        @Override
        public String toString() {
            return delegate.toString();
        }
    }

    private static final class FaultFileChannel extends FileChannel {
        private final FileChannel delegate;
        private final FaultConfig faults;

        FaultFileChannel(FileChannel delegate, FaultConfig faults) {
            this.delegate = delegate;
            this.faults = faults;
        }

        @Override
        public int read(ByteBuffer dst) throws IOException {
            return delegate.read(dst);
        }

        @Override
        public long read(ByteBuffer[] dsts, int offset, int length) throws IOException {
            return delegate.read(dsts, offset, length);
        }

        @Override
        public int write(ByteBuffer src) throws IOException {
            if (faults.failChannelWrite) {
                throw new IOException("simulated write failure");
            }
            return delegate.write(src);
        }

        @Override
        public long write(ByteBuffer[] srcs, int offset, int length) throws IOException {
            return delegate.write(srcs, offset, length);
        }

        @Override
        public long position() throws IOException {
            return delegate.position();
        }

        @Override
        public FileChannel position(long newPosition) throws IOException {
            delegate.position(newPosition);
            return this;
        }

        @Override
        public long size() throws IOException {
            return delegate.size();
        }

        @Override
        public FileChannel truncate(long size) throws IOException {
            delegate.truncate(size);
            return this;
        }

        @Override
        public void force(boolean metaData) throws IOException {
            delegate.force(metaData);
        }

        @Override
        public long transferTo(long position, long count, WritableByteChannel target) throws IOException {
            return delegate.transferTo(position, count, target);
        }

        @Override
        public long transferFrom(ReadableByteChannel src, long position, long count) throws IOException {
            return delegate.transferFrom(src, position, count);
        }

        @Override
        public int read(ByteBuffer dst, long position) throws IOException {
            return delegate.read(dst, position);
        }

        @Override
        public int write(ByteBuffer src, long position) throws IOException {
            return delegate.write(src, position);
        }

        @Override
        public MappedByteBuffer map(MapMode mode, long position, long size) throws IOException {
            return delegate.map(mode, position, size);
        }

        @Override
        public FileLock lock(long position, long size, boolean shared) throws IOException {
            return delegate.lock(position, size, shared);
        }

        @Override
        public FileLock tryLock(long position, long size, boolean shared) throws IOException {
            return delegate.tryLock(position, size, shared);
        }

        @Override
        protected void implCloseChannel() throws IOException {
            faults.channelClosed.set(true);
            delegate.close();
            if (faults.failChannelClose) {
                throw new IOException("simulated close failure");
            }
        }
    }
}
