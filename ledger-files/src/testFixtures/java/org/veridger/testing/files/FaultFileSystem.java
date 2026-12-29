// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing.files;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.AsynchronousFileChannel;
import java.nio.channels.CompletionHandler;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.file.AccessMode;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.spi.FileSystemProvider;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The default file system of the host with faults put in where a test asks for them: an operation on a path fails with
 * an {@link IOException}, a path is reported as a symbolic link, a path shows a grant to another account that cannot be
 * taken away (an ACL entry on a file system with ACLs, the read permission of the group on a POSIX one), and an account lookup fails.
 * Everything else is done on the real files of the host, so what the code under test leaves behind is read back with
 * the ordinary {@code java.nio.file.Files} on the real paths ({@link #real}).
 */
public final class FaultFileSystem extends FileSystem {

    /** The operations a fault can be put on. */
    public enum Operation {
        CREATE_DIRECTORY, LIST, READ, WRITE, MOVE, DELETE, ACCESS, READ_ATTRIBUTES
    }

    /** What another program does on the real path in between. */
    @FunctionalInterface
    public interface Meanwhile {

        void on(Path realPath) throws IOException;
    }

    /** An account no installation has: the principal of the grant that {@link #exposed} paths show. */
    public record Stranger(String getName) implements UserPrincipal {
    }

    private final FileSystem delegate;
    private final Provider provider;
    private final Map<Operation, Predicate<Path>> failures = new HashMap<>();
    private final Map<Operation, Meanwhile> interruptions = new HashMap<>();
    private @Nullable Meanwhile whileReading;
    private @Nullable String swappedContent;
    private Predicate<Path> links = _ -> false;
    private Predicate<Path> exposed = _ -> false;
    private Predicate<Path> others = _ -> false;
    private Predicate<Path> nonDirectories = _ -> false;
    private @Nullable BiFunction<Path, LinkOption[], @Nullable Path> realPathOverride;
    private Function<String, @Nullable IOException> lookupFailure = _ -> null;
    private final List<String> calls = new ArrayList<>();
    private final List<AsynchronousFileChannel> asynchronousChannels = new CopyOnWriteArrayList<>();
    private @Nullable Throwable lockFailure;
    private final List<FileChannel> fileChannels = new CopyOnWriteArrayList<>();
    private boolean closeFails;
    private boolean writeFails;
    private Predicate<Path> vanished = _ -> false;

    public FaultFileSystem(FileSystem delegate) {
        this.delegate = delegate;
        this.provider = new Provider(delegate.provider());
    }

    /** The same path on this file system. */
    public Path wrap(Path realPath) {
        return new FaultPath(this, realPath);
    }

    private @Nullable Path wrapOrNull(@Nullable Path realPath) {
        return realPath == null ? null : new FaultPath(this, realPath);
    }

    /** The path of the host behind a path of this file system. */
    public static Path real(Path path) {
        return path instanceof FaultPath fault ? fault.delegate : path;
    }

    /** The operation fails with an {@code IOException} on every path the test accepts. */
    public FaultFileSystem failing(Operation operation, Predicate<Path> on) {
        failures.put(operation, on);
        return this;
    }

    /** Another program does {@code first} right before the operation is done, once: on the first path it is asked for. */
    public FaultFileSystem before(Operation operation, Meanwhile first) {
        interruptions.put(operation, first);
        return this;
    }

    /** Another program does {@code first} on a file that is open for reading, once, right before its first bytes are read. */
    public FaultFileSystem whileReading(Meanwhile first) {
        this.whileReading = first;
        return this;
    }

    /**
     * Another file with {@code content} takes the path of a file right before it is moved, as an account that may write into the
     * folder can do it.
     */
    public FaultFileSystem swapsBeforeMove(String content) {
        this.swappedContent = content;
        return this;
    }

    private void swap(Path source) throws IOException {
        if (swappedContent != null) {
            Files.delete(real(source));
            Files.writeString(real(source), swappedContent);
        }
    }

    /** The paths the test accepts are reported as symbolic links. */
    public FaultFileSystem links(Predicate<Path> on) {
        this.links = on;
        return this;
    }

    /** The paths the test accepts show a grant to {@link Stranger} that setting their access does not remove. */
    public FaultFileSystem exposed(Predicate<Path> on) {
        this.exposed = on;
        return this;
    }

    /** The paths the test accepts are reported as neither a regular file nor a directory nor a link. */
    public FaultFileSystem others(Predicate<Path> on) {
        this.others = on;
        return this;
    }

    /** The paths the test accepts are reported as non-directories on basic attribute reads. */
    public FaultFileSystem nonDirectories(Predicate<Path> on) {
        this.nonDirectories = on;
        return this;
    }

    /** Overrides {@link Path#toRealPath(LinkOption...)} when the function returns a non-null path. */
    public FaultFileSystem realPaths(BiFunction<Path, LinkOption[], @Nullable Path> override) {
        this.realPathOverride = override;
        return this;
    }

    /** The predicate holds the {@code n}th time it holds for {@code on}, and only then. */
    public static Predicate<Path> nth(int n, Predicate<Path> on) {
        java.util.concurrent.atomic.AtomicInteger seen = new java.util.concurrent.atomic.AtomicInteger();
        return path -> on.test(path) && seen.incrementAndGet() == n;
    }

    /** An account lookup by a name fails with the exception the function answers (null: the lookup is done). */
    public FaultFileSystem lookups(Function<String, @Nullable IOException> failure) {
        this.lookupFailure = failure;
        return this;
    }

    /** The faulted operations that were asked for, in order ({@code <operation> <file name>}). */
    public List<String> calls() {
        return List.copyOf(calls);
    }

    /** Every asynchronous file channel opened on this file system, in order, so a test can see which were closed. */
    public List<AsynchronousFileChannel> asynchronousChannels() {
        return List.copyOf(asynchronousChannels);
    }

    /**
     * A lock asked for on an asynchronous file channel opened from now on ends with {@code failure}, and closing that channel
     * closes the real one and then fails.
     */
    public FaultFileSystem failingLocks(Throwable failure) {
        this.lockFailure = failure;
        return this;
    }

    /** Every file channel opened on this file system, in order, so a test can see which were closed. */
    public List<FileChannel> fileChannels() {
        return List.copyOf(fileChannels);
    }

    /** Closing a file channel opened from now on closes the real one and then fails. */
    public FaultFileSystem failingCloses() {
        this.closeFails = true;
        return this;
    }

    /** A file channel opened from now on opens the real file and then fails to write to it. */
    public FaultFileSystem failingWrites() {
        this.writeFails = true;
        return this;
    }

    /** The paths the test accepts are gone when their basic attributes are read, though a listing still named them. */
    public FaultFileSystem vanished(Predicate<Path> on) {
        this.vanished = on;
        return this;
    }

    private void check(Operation operation, Path path) throws IOException {
        Path real = real(path);
        if (failures.getOrDefault(operation, _ -> false).test(real)) {
            calls.add(operation + " " + real.getFileName());
            throw new IOException("simulated " + operation + " failure");
        }
        Meanwhile first = interruptions.remove(operation);
        if (first != null) {
            first.on(real);
        }
    }

    @Override
    public FileSystemProvider provider() {
        return provider;
    }

    @Override
    public void close() {
        throw new UnsupportedOperationException("the default file system cannot be closed");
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
        List<Path> roots = new ArrayList<>();
        delegate.getRootDirectories().forEach(root -> roots.add(wrap(root)));
        return roots;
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
        PathMatcher matcher = delegate.getPathMatcher(syntaxAndPattern);
        return path -> matcher.matches(real(path));
    }

    @Override
    public UserPrincipalLookupService getUserPrincipalLookupService() {
        UserPrincipalLookupService real = delegate.getUserPrincipalLookupService();
        return new UserPrincipalLookupService() {
            @Override
            public UserPrincipal lookupPrincipalByName(String name) throws IOException {
                IOException failure = lookupFailure.apply(name);
                if (failure != null) {
                    calls.add("LOOKUP " + name);
                    throw failure;
                }
                return real.lookupPrincipalByName(name);
            }

            @Override
            public GroupPrincipal lookupPrincipalByGroupName(String group) throws IOException {
                return real.lookupPrincipalByGroupName(group);
            }
        };
    }

    @Override
    public WatchService newWatchService() throws IOException {
        return delegate.newWatchService();
    }

    @RequiredArgsConstructor
    private final class Provider extends FileSystemProvider {

        private final FileSystemProvider real;

        @Override
        public String getScheme() {
            return real.getScheme();
        }

        @Override
        public FileSystem newFileSystem(URI uri, Map<String, ?> env) {
            throw new UnsupportedOperationException();
        }

        @Override
        public FileSystem getFileSystem(URI uri) {
            return FaultFileSystem.this;
        }

        @Override
        public Path getPath(URI uri) {
            return wrap(real.getPath(uri));
        }

        @Override
        public SeekableByteChannel newByteChannel(Path path, Set<? extends OpenOption> options,
                FileAttribute<?>... attrs) throws IOException {
            boolean writes = options.contains(StandardOpenOption.WRITE) || options.contains(StandardOpenOption.APPEND);
            if (closeFails) {
                return newFileChannel(path, options, attrs);
            }
            check(writes ? Operation.WRITE : Operation.READ, path);
            return real.newByteChannel(real(path), options, attrs);
        }

        @Override
        public FileChannel newFileChannel(Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs)
                throws IOException {
            boolean writes = options.contains(StandardOpenOption.WRITE) || options.contains(StandardOpenOption.APPEND);
            check(writes ? Operation.WRITE : Operation.READ, path);
            FileChannel channel = real.newFileChannel(real(path), options, attrs);
            fileChannels.add(channel);
            if (writeFails) {
                return new UnwritableChannel(channel);
            }
            Meanwhile first = whileReading;
            if (first != null && !writes) {
                whileReading = null;
                return new InterruptedChannel(channel, first, real(path));
            }
            return closeFails ? new UnclosableChannel(channel) : channel;
        }

        @Override
        public AsynchronousFileChannel newAsynchronousFileChannel(Path path, Set<? extends OpenOption> options,
                ExecutorService executor, FileAttribute<?>... attrs) throws IOException {
            boolean writes = options.contains(StandardOpenOption.WRITE) || options.contains(StandardOpenOption.APPEND);
            check(writes ? Operation.WRITE : Operation.READ, path);
            AsynchronousFileChannel channel = real.newAsynchronousFileChannel(real(path), options, executor, attrs);
            asynchronousChannels.add(channel);
            return lockFailure == null ? channel : new UnlockableChannel(channel, lockFailure);
        }

        @Override
        public DirectoryStream<Path> newDirectoryStream(Path dir, DirectoryStream.Filter<? super Path> filter)
                throws IOException {
            check(Operation.LIST, dir);
            DirectoryStream<Path> inner = real.newDirectoryStream(real(dir), entry -> filter.accept(wrap(entry)));
            return inner instanceof SecureDirectoryStream<Path> secure ? new SecureEntries(secure, dir) : new Entries(inner);
        }

        @Override
        public void createDirectory(Path dir, FileAttribute<?>... attrs) throws IOException {
            check(Operation.CREATE_DIRECTORY, dir);
            real.createDirectory(real(dir), attrs);
        }

        @Override
        public void delete(Path path) throws IOException {
            check(Operation.DELETE, path);
            real.delete(real(path));
        }

        @Override
        public void copy(Path source, Path target, CopyOption... options) throws IOException {
            real.copy(real(source), real(target), options);
        }

        @Override
        public void move(Path source, Path target, CopyOption... options) throws IOException {
            check(Operation.MOVE, source);
            swap(source);
            real.move(real(source), real(target), options);
        }

        @Override
        public boolean isSameFile(Path path, Path path2) throws IOException {
            return real.isSameFile(real(path), real(path2));
        }

        @Override
        public boolean isHidden(Path path) throws IOException {
            return real.isHidden(real(path));
        }

        @Override
        public FileStore getFileStore(Path path) throws IOException {
            return real.getFileStore(real(path));
        }

        @Override
        public void checkAccess(Path path, AccessMode... modes) throws IOException {
            check(Operation.ACCESS, path);
            real.checkAccess(real(path), modes);
        }

        @Override
        public <V extends FileAttributeView> V getFileAttributeView(Path path, Class<V> type, LinkOption... options) {
            V view = real.getFileAttributeView(real(path), type, options);
            if (view instanceof AclFileAttributeView acl && exposed.test(real(path))) {
                return type.cast(new ExposedAcl(acl));
            }
            return view;
        }

        @Override
        public <A extends BasicFileAttributes> A readAttributes(Path path, Class<A> type, LinkOption... options)
                throws IOException {
            check(Operation.READ_ATTRIBUTES, path);
            if (vanished.test(real(path))) {
                throw new NoSuchFileException(real(path).toString());
            }
            A attributes = real.readAttributes(real(path), type, options);
            if (attributes instanceof PosixFileAttributes posix && exposed.test(real(path))) {
                return type.cast(new ExposedPosix(posix));
            }
            if (type == BasicFileAttributes.class && others.test(real(path))) {
                return type.cast(new OtherAttributes(attributes));
            }
            // a link is seen as one only when it is not followed: followed, it is the file it points at
            if (type == BasicFileAttributes.class && List.of(options).contains(LinkOption.NOFOLLOW_LINKS)
                    && links.test(real(path))) {
                return type.cast(new LinkAttributes(attributes));
            }
            if (type == BasicFileAttributes.class && nonDirectories.test(real(path))) {
                return type.cast(new NonDirectoryAttributes(attributes));
            }
            return attributes;
        }

        @Override
        public Map<String, Object> readAttributes(Path path, String attributes, LinkOption... options)
                throws IOException {
            return real.readAttributes(real(path), attributes, options);
        }

        @Override
        public void setAttribute(Path path, String attribute, Object value, LinkOption... options) throws IOException {
            real.setAttribute(real(path), attribute, value, options);
        }
    }

    /** The entries of a real directory as paths of this file system. */
    @RequiredArgsConstructor
    private class Entries implements DirectoryStream<Path> {

        private final DirectoryStream<Path> real;

        @Override
        public Iterator<Path> iterator() {
            Iterator<Path> entries = real.iterator();
            return new Iterator<>() {
                @Override
                public boolean hasNext() {
                    return entries.hasNext();
                }

                @Override
                public Path next() {
                    return wrap(entries.next());
                }
            };
        }

        @Override
        public void close() throws IOException {
            real.close();
        }
    }

    /** As {@link Entries}, for a host that opens the entries relative to the open directory: the same faults, by the full path. */
    private final class SecureEntries extends Entries implements SecureDirectoryStream<Path> {

        private final SecureDirectoryStream<Path> secure;
        private final Path directory;

        SecureEntries(SecureDirectoryStream<Path> secure, Path directory) {
            super(secure);
            this.secure = secure;
            this.directory = directory;
        }

        @Override
        public SecureDirectoryStream<Path> newDirectoryStream(Path path, LinkOption... options) throws IOException {
            check(Operation.LIST, directory.resolve(path));
            return new SecureEntries(secure.newDirectoryStream(real(path), options), directory.resolve(path));
        }

        @Override
        public SeekableByteChannel newByteChannel(Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs)
                throws IOException {
            check(options.contains(StandardOpenOption.WRITE) ? Operation.WRITE : Operation.READ, directory.resolve(path));
            return secure.newByteChannel(real(path), options, attrs);
        }

        @Override
        public void deleteFile(Path path) throws IOException {
            check(Operation.DELETE, directory.resolve(path));
            secure.deleteFile(real(path));
        }

        @Override
        public void deleteDirectory(Path path) throws IOException {
            check(Operation.DELETE, directory.resolve(path));
            secure.deleteDirectory(real(path));
        }

        @Override
        public void move(Path source, SecureDirectoryStream<Path> targetDirectory, Path target) throws IOException {
            check(Operation.MOVE, directory.resolve(source));
            swap(directory.resolve(source));
            secure.move(real(source),
                    targetDirectory instanceof SecureEntries wrapped ? wrapped.secure : targetDirectory, real(target));
        }

        @Override
        public <V extends FileAttributeView> V getFileAttributeView(Class<V> type) {
            return secure.getFileAttributeView(type);
        }

        @Override
        public <V extends FileAttributeView> V getFileAttributeView(Path path, Class<V> type, LinkOption... options) {
            return secure.getFileAttributeView(real(path), type, options);
        }
    }

    /** A file channel that does everything on the real one. */
    @RequiredArgsConstructor
    private static class RealChannel extends FileChannel {

        final FileChannel real;

        @Override
        protected void implCloseChannel() throws IOException {
            real.close();
        }

        @Override
        public int read(ByteBuffer into) throws IOException {
            return real.read(into);
        }

        @Override
        public long read(ByteBuffer[] into, int offset, int length) throws IOException {
            return real.read(into, offset, length);
        }

        @Override
        public int read(ByteBuffer into, long position) throws IOException {
            return real.read(into, position);
        }

        @Override
        public int write(ByteBuffer from) throws IOException {
            return real.write(from);
        }

        @Override
        public long write(ByteBuffer[] from, int offset, int length) throws IOException {
            return real.write(from, offset, length);
        }

        @Override
        public int write(ByteBuffer from, long position) throws IOException {
            return real.write(from, position);
        }

        @Override
        public long position() throws IOException {
            return real.position();
        }

        @Override
        public FileChannel position(long position) throws IOException {
            real.position(position);
            return this;
        }

        @Override
        public long size() throws IOException {
            return real.size();
        }

        @Override
        public FileChannel truncate(long size) throws IOException {
            real.truncate(size);
            return this;
        }

        @Override
        public void force(boolean metaData) throws IOException {
            real.force(metaData);
        }

        @Override
        public long transferTo(long position, long count, WritableByteChannel target) throws IOException {
            return real.transferTo(position, count, target);
        }

        @Override
        public long transferFrom(ReadableByteChannel source, long position, long count) throws IOException {
            return real.transferFrom(source, position, count);
        }

        @Override
        public MappedByteBuffer map(MapMode mode, long position, long size) throws IOException {
            return real.map(mode, position, size);
        }

        @Override
        public FileLock lock(long position, long size, boolean shared) throws IOException {
            return real.lock(position, size, shared);
        }

        @Override
        public @Nullable FileLock tryLock(long position, long size, boolean shared) throws IOException {
            return real.tryLock(position, size, shared);
        }
    }

    /** A file channel whose close fails after it closed the real channel. */
    private static final class UnclosableChannel extends RealChannel {

        UnclosableChannel(FileChannel real) {
            super(real);
        }

        @Override
        protected void implCloseChannel() throws IOException {
            super.implCloseChannel();
            throw new IOException("simulated CLOSE failure");
        }
    }

    /** A file channel whose file another program touches once, before the first bytes are read. */
    private static final class InterruptedChannel extends RealChannel {

        private final Path file;
        private @Nullable Meanwhile first;

        InterruptedChannel(FileChannel real, Meanwhile first, Path file) {
            super(real);
            this.first = first;
            this.file = file;
        }

        @Override
        public int read(ByteBuffer into) throws IOException {
            Meanwhile interruption = first;
            if (interruption != null) {
                first = null;
                interruption.on(file);
            }
            return super.read(into);
        }
    }

    /** A file channel that is open and cannot be written to. */
    private static final class UnwritableChannel extends RealChannel {

        UnwritableChannel(FileChannel real) {
            super(real);
        }

        @Override
        public int write(ByteBuffer from) throws IOException {
            throw new IOException("simulated WRITE failure");
        }
    }

    /** A channel whose locks end with {@code failure} and whose close fails after it closed the real channel. */
    @RequiredArgsConstructor
    private static final class UnlockableChannel extends AsynchronousFileChannel {

        private final AsynchronousFileChannel real;
        private final Throwable failure;

        @Override
        public Future<FileLock> lock(long position, long size, boolean shared) {
            return CompletableFuture.failedFuture(failure);
        }

        @Override
        public <A> void lock(long position, long size, boolean shared, A attachment,
                CompletionHandler<FileLock, ? super A> handler) {
            handler.failed(failure, attachment);
        }

        @Override
        public FileLock tryLock(long position, long size, boolean shared) throws IOException {
            throw new IOException(failure);
        }

        @Override
        public void close() throws IOException {
            real.close();
            throw new IOException("simulated CLOSE failure");
        }

        @Override
        public boolean isOpen() {
            return real.isOpen();
        }

        @Override
        public long size() throws IOException {
            return real.size();
        }

        @Override
        public AsynchronousFileChannel truncate(long size) throws IOException {
            return real.truncate(size);
        }

        @Override
        public void force(boolean metaData) throws IOException {
            real.force(metaData);
        }

        @Override
        public <A> void read(ByteBuffer into, long position, A attachment, CompletionHandler<Integer, ? super A> handler) {
            real.read(into, position, attachment, handler);
        }

        @Override
        public Future<Integer> read(ByteBuffer into, long position) {
            return real.read(into, position);
        }

        @Override
        public <A> void write(ByteBuffer from, long position, A attachment, CompletionHandler<Integer, ? super A> handler) {
            real.write(from, position, attachment, handler);
        }

        @Override
        public Future<Integer> write(ByteBuffer from, long position) {
            return real.write(from, position);
        }
    }

    /** An ACL that shows a grant of reading to {@link Stranger} besides what is set. */
    private record ExposedAcl(AclFileAttributeView real) implements AclFileAttributeView {

        @Override
        public String name() {
            return real.name();
        }

        @Override
        public List<AclEntry> getAcl() throws IOException {
            List<AclEntry> acl = new ArrayList<>(real.getAcl());
            acl.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(new Stranger("stranger"))
                    .setPermissions(EnumSet.of(AclEntryPermission.READ_DATA)).build());
            return acl;
        }

        @Override
        public void setAcl(List<AclEntry> acl) throws IOException {
            real.setAcl(acl);
        }

        @Override
        public UserPrincipal getOwner() throws IOException {
            return real.getOwner();
        }

        @Override
        public void setOwner(UserPrincipal owner) throws IOException {
            real.setOwner(owner);
        }
    }

    /** POSIX attributes that show the read permission of the group besides the real mode. */
    private record ExposedPosix(PosixFileAttributes real) implements PosixFileAttributes {

        @Override
        public UserPrincipal owner() {
            return real.owner();
        }

        @Override
        public GroupPrincipal group() {
            return real.group();
        }

        @Override
        public Set<PosixFilePermission> permissions() {
            Set<PosixFilePermission> mode = EnumSet.noneOf(PosixFilePermission.class);
            mode.addAll(real.permissions());
            mode.add(PosixFilePermission.GROUP_READ);
            return mode;
        }

        @Override
        public FileTime lastModifiedTime() {
            return real.lastModifiedTime();
        }

        @Override
        public FileTime lastAccessTime() {
            return real.lastAccessTime();
        }

        @Override
        public FileTime creationTime() {
            return real.creationTime();
        }

        @Override
        public boolean isRegularFile() {
            return real.isRegularFile();
        }

        @Override
        public boolean isDirectory() {
            return real.isDirectory();
        }

        @Override
        public boolean isSymbolicLink() {
            return real.isSymbolicLink();
        }

        @Override
        public boolean isOther() {
            return real.isOther();
        }

        @Override
        public long size() {
            return real.size();
        }

        @Override
        public Object fileKey() {
            return real.fileKey();
        }
    }

    /** Basic attributes of a file that is neither regular nor a directory nor a link (a device, a pipe). */
    private record OtherAttributes(BasicFileAttributes real) implements BasicFileAttributes {

        @Override
        public FileTime lastModifiedTime() {
            return real.lastModifiedTime();
        }

        @Override
        public FileTime lastAccessTime() {
            return real.lastAccessTime();
        }

        @Override
        public FileTime creationTime() {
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
            return false;
        }

        @Override
        public boolean isOther() {
            return true;
        }

        @Override
        public long size() {
            return real.size();
        }

        @Override
        public Object fileKey() {
            return real.fileKey();
        }
    }

    /** Basic attributes of a symbolic link, read without following it (no regular file, no directory). */
    private record LinkAttributes(BasicFileAttributes real) implements BasicFileAttributes {

        @Override
        public FileTime lastModifiedTime() {
            return real.lastModifiedTime();
        }

        @Override
        public FileTime lastAccessTime() {
            return real.lastAccessTime();
        }

        @Override
        public FileTime creationTime() {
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
            return true;
        }

        @Override
        public boolean isOther() {
            return false;
        }

        @Override
        public long size() {
            return real.size();
        }

        @Override
        public Object fileKey() {
            return real.fileKey();
        }
    }

    /** Basic attributes that report an existing path as neither a directory nor a link or reparse point. */
    private record NonDirectoryAttributes(BasicFileAttributes real) implements BasicFileAttributes {

        @Override
        public FileTime lastModifiedTime() {
            return real.lastModifiedTime();
        }

        @Override
        public FileTime lastAccessTime() {
            return real.lastAccessTime();
        }

        @Override
        public FileTime creationTime() {
            return real.creationTime();
        }

        @Override
        public boolean isRegularFile() {
            return true;
        }

        @Override
        public boolean isDirectory() {
            return false;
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
            return real.size();
        }

        @Override
        public Object fileKey() {
            return real.fileKey();
        }
    }

    private record FaultPath(FaultFileSystem fs, Path delegate) implements Path {

        @Override
        public FileSystem getFileSystem() {
            return fs;
        }

        @Override
        public boolean isAbsolute() {
            return delegate.isAbsolute();
        }

        @Override
        public @Nullable Path getRoot() {
            return fs.wrapOrNull(delegate.getRoot());
        }

        @Override
        public @Nullable Path getFileName() {
            return fs.wrapOrNull(delegate.getFileName());
        }

        @Override
        public @Nullable Path getParent() {
            return fs.wrapOrNull(delegate.getParent());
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
            return delegate.startsWith(real(other));
        }

        @Override
        public boolean endsWith(Path other) {
            return delegate.endsWith(real(other));
        }

        @Override
        public Path normalize() {
            return fs.wrap(delegate.normalize());
        }

        @Override
        public Path resolve(Path other) {
            return fs.wrap(delegate.resolve(real(other)));
        }

        @Override
        public Path relativize(Path other) {
            return fs.wrap(delegate.relativize(real(other)));
        }

        @Override
        public URI toUri() {
            return delegate.toUri();
        }

        @Override
        public java.io.File toFile() {
            return delegate.toFile();
        }

        @Override
        public Path toAbsolutePath() {
            return fs.wrap(delegate.toAbsolutePath());
        }

        @Override
        public Path toRealPath(LinkOption... options) throws IOException {
            BiFunction<Path, LinkOption[], @Nullable Path> override = fs.realPathOverride;
            if (override != null) {
                Path overridden = override.apply(delegate, options);
                if (overridden != null) {
                    return fs.wrap(overridden);
                }
            }
            return fs.wrap(delegate.toRealPath(options));
        }

        @Override
        public WatchKey register(WatchService watcher, WatchEvent.Kind<?>[] events, WatchEvent.Modifier... modifiers)
                throws IOException {
            return delegate.register(watcher, events, modifiers);
        }

        @Override
        public int compareTo(Path other) {
            return delegate.compareTo(real(other));
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof FaultPath(FaultFileSystem otherFs, Path otherDelegate) && fs == otherFs
                    && delegate.equals(otherDelegate);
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
}
