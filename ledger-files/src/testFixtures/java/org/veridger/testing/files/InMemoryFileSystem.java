// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing.files;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.AccessMode;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.StandardOpenOption;
import java.nio.file.WatchService;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.DosFileAttributeView;
import java.nio.file.attribute.DosFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.FileOwnerAttributeView;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.attribute.UserPrincipalNotFoundException;
import java.nio.file.spi.FileSystemProvider;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * A file system that lives in memory and says which attribute views it has, so that the POSIX and the DOS branches of this module
 * run on every host. (A Windows host has no POSIX owner, group or mode; a Linux host has no ACL.) Its paths are made by
 * {@link #path(String)}; what a path stands for is a {@link Node} the test puts in with {@link #add} and reads back to see what the
 * code under test changed. Only what the module calls is implemented; everything else is refused.
 */
public final class InMemoryFileSystem extends FileSystem {

    public static final Set<String> POSIX = Set.of("basic", "posix", "owner", "dos");
    public static final Set<String> DOS_ONLY = Set.of("basic", "dos", "owner");
    public static final Set<String> ACL = Set.of("basic", "acl", "owner", "dos");

    private static final String ROOT = "/";

    public record Account(String name) implements UserPrincipal {

        @Override
        public String getName() {
            return name;
        }
    }

    public record Group(String name) implements GroupPrincipal {

        @Override
        public String getName() {
            return name;
        }
    }

    /** What a path stands for, with a count of the changes made to it. */
    public static final class Node {

        public boolean directory;
        public boolean link;
        public boolean other;
        public UserPrincipal owner = new Account("user");
        public GroupPrincipal group = new Group("users");
        public Set<PosixFilePermission> permissions = PosixFilePermissions.fromString("rwxr-xr-x");
        public boolean readOnly;
        public List<AclEntry> acl = new ArrayList<>();
        public int ownerChanges;
        public int groupChanges;
        public int permissionChanges;
        public int aclChanges;
        /** The identity of the file; none, as on a file system that gives no file keys. */
        public @Nullable Object fileKey;
    }

    private final Set<String> views;
    private Set<String> storeViews;
    private final Map<String, Node> nodes = new HashMap<>();
    private final Map<String, UserPrincipal> users = new HashMap<>();
    private final Provider provider = new Provider();
    private boolean offersPosixView = true;
    private boolean offersDosView = true;
    private boolean offersAclView = true;
    private @Nullable UserPrincipal persistentExposure;
    private boolean unreadableStore;
    private boolean relativePathsStayRelative;
    private @Nullable UserPrincipalLookupService lookup;

    public InMemoryFileSystem(Set<String> views) {
        this.views = views;
        this.storeViews = views;
        // a file system has its root folder, as every real one does; it is not one of the paths a test puts in (nodePaths)
        Node root = new Node();
        root.directory = true;
        nodes.put(ROOT, root);
    }

    /** Overrides the views advertised by the per-volume {@link FileStore}, independent of {@link #supportedFileAttributeViews()}. */
    public InMemoryFileSystem withStoreViews(Set<String> storeViews) {
        this.storeViews = Set.copyOf(storeViews);
        return this;
    }

    /** The accounts are looked up with {@code lookup} instead of the names given by {@link #withUser}. */
    public InMemoryFileSystem withUserLookup(UserPrincipalLookupService lookup) {
        this.lookup = lookup;
        return this;
    }

    /** Registers a user principal name for {@link #getUserPrincipalLookupService()}. */
    public InMemoryFileSystem withUser(String name) {
        users.put(name, new Account(name));
        return this;
    }

    /** Causes {@link AclFileAttributeView#getAcl()} to always include a read grant to {@code strangerName}. */
    public InMemoryFileSystem withPersistentExposure(String strangerName) {
        this.persistentExposure = new Account(strangerName);
        return this;
    }

    /** The file store of every path cannot be read ({@link FileSystemProvider#getFileStore} fails with an IOException). */
    public InMemoryFileSystem withUnreadableStore() {
        this.unreadableStore = true;
        return this;
    }

    /** {@link Path#toAbsolutePath()} of a relative path is the path itself, so its root is null (a path without a root). */
    public InMemoryFileSystem withRelativePathsAsTheyAre() {
        this.relativePathsStayRelative = true;
        return this;
    }

    /** The paths the test or the code under test put in; the root folder is not one of them. */
    public Set<String> nodePaths() {
        return nodes.keySet().stream().filter(name -> !ROOT.equals(name)).collect(Collectors.toUnmodifiableSet());
    }

    /** The provider no longer hands out the view of this name ({@code posix}, {@code dos} or {@code acl}) although the file system lists it. */
    public InMemoryFileSystem withoutView(String view) {
        if ("posix".equals(view)) {
            offersPosixView = false;
        } else if ("dos".equals(view)) {
            offersDosView = false;
        } else {
            offersAclView = false;
        }
        return this;
    }

    public Path path(String name) {
        InMemoryFileSystem self = this;
        return (Path) Proxy.newProxyInstance(InMemoryFileSystem.class.getClassLoader(), new Class<?>[] {Path.class},
                (proxy, method, args) -> {
                    String called = method.getName();
                    if ("getFileSystem".equals(called)) {
                        return self;
                    } else if ("toString".equals(called)) {
                        return name;
                    } else if ("hashCode".equals(called)) {
                        return name.hashCode();
                    } else if ("equals".equals(called)) {
                        return args[0] instanceof Path other && other.getFileSystem() == self
                                && name.equals(other.toString());
                    } else if ("isAbsolute".equals(called)) {
                        return name.startsWith("/");
                    } else if ("toAbsolutePath".equals(called)) {
                        return name.startsWith("/") || relativePathsStayRelative ? proxy : path("/" + name);
                    } else if ("normalize".equals(called)) {
                        return proxy;
                    } else if ("getRoot".equals(called)) {
                        return name.startsWith("/") ? path("/") : null;
                    } else if ("getNameCount".equals(called)) {
                        return segments(name).size();
                    } else if ("getName".equals(called)) {
                        return path(segments(name).get((Integer) args[0]));
                    } else if ("getParent".equals(called)) {
                        int slash = name.lastIndexOf('/');
                        if (slash < 0 || "/".equals(name)) {
                            return null;
                        }
                        return path(slash == 0 ? "/" : name.substring(0, slash));
                    } else if ("getFileName".equals(called)) {
                        int slash = name.lastIndexOf('/');
                        return path(slash >= 0 ? name.substring(slash + 1) : name);
                    } else if ("resolve".equals(called) && args != null && args.length == 1) {
                        String child = args[0].toString();
                        return path(name.endsWith("/") ? name + child : name + "/" + child);
                    }
                    throw new UnsupportedOperationException(called);
                });
    }

    private static List<String> segments(String name) {
        return Arrays.stream(name.split("/")).filter(segment -> !segment.isEmpty()).toList();
    }

    /** Puts a file or a directory in, and gives it back for the test to read and set. */
    public Node add(Path path, boolean directory) {
        Node node = new Node();
        node.directory = directory;
        nodes.put(path.toString(), node);
        return node;
    }

    public @Nullable Node node(Path path) {
        return nodes.get(path.toString());
    }

    @Override
    public FileSystemProvider provider() {
        return provider;
    }

    @Override
    public Set<String> supportedFileAttributeViews() {
        return views;
    }

    @Override
    public UserPrincipalLookupService getUserPrincipalLookupService() {
        if (lookup != null) {
            return lookup;
        }
        return new UserPrincipalLookupService() {
            @Override
            public UserPrincipal lookupPrincipalByName(String name) throws IOException {
                UserPrincipal known = users.get(name);
                if (known != null) {
                    return known;
                }
                throw new UserPrincipalNotFoundException(name);
            }

            @Override
            public GroupPrincipal lookupPrincipalByGroupName(String group) throws IOException {
                throw new UserPrincipalNotFoundException(group);
            }
        };
    }

    @Override
    public void close() {
        // nothing is held outside the memory of the test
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
    public Path getPath(String first, String... more) {
        return path(first);
    }

    @Override
    public PathMatcher getPathMatcher(String syntaxAndPattern) {
        throw new UnsupportedOperationException();
    }

    @Override
    public WatchService newWatchService() {
        throw new UnsupportedOperationException();
    }

    private Node existing(Path path) throws IOException {
        Node node = nodes.get(path.toString());
        if (node == null) {
            throw new NoSuchFileException(path.toString());
        }
        return node;
    }

    private record Attributes(Node node) implements PosixFileAttributes, DosFileAttributes {

        @Override
        public UserPrincipal owner() {
            return node.owner;
        }

        @Override
        public GroupPrincipal group() {
            return node.group;
        }

        @Override
        public Set<PosixFilePermission> permissions() {
            return Set.copyOf(node.permissions);
        }

        @Override
        public FileTime lastModifiedTime() {
            return FileTime.fromMillis(0);
        }

        @Override
        public FileTime lastAccessTime() {
            return FileTime.fromMillis(0);
        }

        @Override
        public FileTime creationTime() {
            return FileTime.fromMillis(0);
        }

        @Override
        public boolean isRegularFile() {
            return !node.directory && !node.link && !node.other;
        }

        @Override
        public boolean isDirectory() {
            return node.directory;
        }

        @Override
        public boolean isSymbolicLink() {
            return node.link;
        }

        @Override
        public boolean isOther() {
            return node.other;
        }

        @Override
        public long size() {
            return 0;
        }

        @Override
        public @Nullable Object fileKey() {
            return node.fileKey;
        }

        @Override
        public boolean isReadOnly() {
            return node.readOnly;
        }

        @Override
        public boolean isHidden() {
            return false;
        }

        @Override
        public boolean isArchive() {
            return false;
        }

        @Override
        public boolean isSystem() {
            return false;
        }
    }

    private final class PosixView implements PosixFileAttributeView {

        private final Path path;

        PosixView(Path path) {
            this.path = path;
        }

        @Override
        public String name() {
            return "posix";
        }

        @Override
        public PosixFileAttributes readAttributes() throws IOException {
            return new Attributes(existing(path));
        }

        @Override
        public void setPermissions(Set<PosixFilePermission> perms) throws IOException {
            Node node = existing(path);
            node.permissions = Set.copyOf(perms);
            node.permissionChanges++;
        }

        @Override
        public void setGroup(GroupPrincipal group) throws IOException {
            Node node = existing(path);
            node.group = group;
            node.groupChanges++;
        }

        @Override
        public UserPrincipal getOwner() throws IOException {
            return existing(path).owner;
        }

        @Override
        public void setOwner(UserPrincipal owner) throws IOException {
            Node node = existing(path);
            node.owner = owner;
            node.ownerChanges++;
        }

        @Override
        public void setTimes(FileTime lastModifiedTime, FileTime lastAccessTime, FileTime createTime) {
            throw new UnsupportedOperationException();
        }
    }

    private final class DosView implements DosFileAttributeView {

        private final Path path;

        DosView(Path path) {
            this.path = path;
        }

        @Override
        public String name() {
            return "dos";
        }

        @Override
        public DosFileAttributes readAttributes() throws IOException {
            return new Attributes(existing(path));
        }

        @Override
        public void setReadOnly(boolean value) throws IOException {
            existing(path).readOnly = value;
        }

        @Override
        public void setHidden(boolean value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setSystem(boolean value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setArchive(boolean value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setTimes(FileTime lastModifiedTime, FileTime lastAccessTime, FileTime createTime) {
            throw new UnsupportedOperationException();
        }
    }

    private final class AclView implements AclFileAttributeView {

        private final Path path;

        AclView(Path path) {
            this.path = path;
        }

        @Override
        public String name() {
            return "acl";
        }

        @Override
        public List<AclEntry> getAcl() throws IOException {
            List<AclEntry> entries = new ArrayList<>(existing(path).acl);
            if (persistentExposure != null) {
                entries.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(persistentExposure)
                        .setPermissions(Set.of(AclEntryPermission.READ_DATA)).build());
            }
            return List.copyOf(entries);
        }

        @Override
        public void setAcl(List<AclEntry> acl) throws IOException {
            Node node = existing(path);
            node.acl = new ArrayList<>(acl);
            node.aclChanges++;
        }

        @Override
        public UserPrincipal getOwner() throws IOException {
            return existing(path).owner;
        }

        @Override
        public void setOwner(UserPrincipal owner) throws IOException {
            Node node = existing(path);
            node.owner = owner;
            node.ownerChanges++;
        }
    }

    private final class Provider extends FileSystemProvider {

        @Override
        public String getScheme() {
            return "memory";
        }

        @Override
        public FileSystem newFileSystem(URI uri, Map<String, ?> env) {
            throw new UnsupportedOperationException();
        }

        @Override
        public FileSystem getFileSystem(URI uri) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Path getPath(URI uri) {
            throw new UnsupportedOperationException();
        }

        @Override
        public SeekableByteChannel newByteChannel(Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs)
                throws IOException {
            if (options.contains(StandardOpenOption.CREATE_NEW)) {
                if (nodes.containsKey(path.toString())) {
                    throw new FileAlreadyExistsException(path.toString());
                }
                Node node = add(path, false);
                applyAttributes(node, attrs);
            }
            return new SeekableByteChannel() {
                private boolean open = true;

                @Override
                public int read(ByteBuffer dst) {
                    return -1;
                }

                @Override
                public int write(ByteBuffer src) {
                    int remaining = src.remaining();
                    src.position(src.limit());
                    return remaining;
                }

                @Override
                public long position() {
                    return 0;
                }

                @Override
                public SeekableByteChannel position(long newPosition) {
                    return this;
                }

                @Override
                public long size() {
                    return 0;
                }

                @Override
                public SeekableByteChannel truncate(long size) {
                    return this;
                }

                @Override
                public boolean isOpen() {
                    return open;
                }

                @Override
                public void close() {
                    open = false;
                }
            };
        }

        @Override
        public DirectoryStream<Path> newDirectoryStream(Path dir, DirectoryStream.Filter<? super Path> filter) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void createDirectory(Path dir, FileAttribute<?>... attrs) throws IOException {
            if (nodes.containsKey(dir.toString())) {
                throw new FileAlreadyExistsException(dir.toString());
            }
            Node node = add(dir, true);
            applyAttributes(node, attrs);
        }

        private static void applyAttributes(Node node, FileAttribute<?>... attrs) {
            for (FileAttribute<?> attribute : attrs) {
                if ("posix:permissions".equals(attribute.name()) && attribute.value() instanceof Set<?> permissions) {
                    node.permissions = permissions.stream().map(PosixFilePermission.class::cast)
                            .collect(Collectors.toUnmodifiableSet());
                } else if ("acl:acl".equals(attribute.name()) && attribute.value() instanceof List<?> aclEntries) {
                    node.acl = aclEntries.stream().map(AclEntry.class::cast)
                            .collect(Collectors.toCollection(ArrayList::new));
                }
            }
        }

        @Override
        public void delete(Path path) throws IOException {
            if (nodes.remove(path.toString()) == null) {
                throw new NoSuchFileException(path.toString());
            }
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
            return path.toString().equals(path2.toString());
        }

        @Override
        public boolean isHidden(Path path) {
            return false;
        }

        @Override
        public FileStore getFileStore(Path path) throws IOException {
            existing(path);
            if (unreadableStore) {
                throw new IOException("the file store cannot be read");
            }
            Set<String> effective = storeViews;
            return new FileStore() {
                @Override
                public String name() {
                    return "in-memory";
                }

                @Override
                public String type() {
                    return "mem";
                }

                @Override
                public boolean isReadOnly() {
                    return false;
                }

                @Override
                public long getTotalSpace() {
                    return 0;
                }

                @Override
                public long getUsableSpace() {
                    return 0;
                }

                @Override
                public long getUnallocatedSpace() {
                    return 0;
                }

                @Override
                public boolean supportsFileAttributeView(Class<? extends FileAttributeView> type) {
                    if (type == PosixFileAttributeView.class) {
                        return effective.contains("posix");
                    }
                    if (type == AclFileAttributeView.class) {
                        return effective.contains("acl");
                    }
                    if (type == DosFileAttributeView.class) {
                        return effective.contains("dos");
                    }
                    return effective.contains("basic");
                }

                @Override
                public boolean supportsFileAttributeView(String name) {
                    return effective.contains(name);
                }

                @Override
                public <V extends java.nio.file.attribute.FileStoreAttributeView> @Nullable V getFileStoreAttributeView(
                        Class<V> type) {
                    return null;
                }

                @Override
                public @Nullable Object getAttribute(String attribute) {
                    return null;
                }
            };
        }

        @Override
        public void checkAccess(Path path, AccessMode... modes) throws IOException {
            existing(path);
        }

        @Override
        public <V extends FileAttributeView> @Nullable V getFileAttributeView(Path path, Class<V> type, LinkOption... options) {
            // as a real provider: no view of a kind the file system does not list
            if (type == PosixFileAttributeView.class && offersPosixView && views.contains("posix")) {
                return type.cast(new PosixView(path));
            }
            if (type == DosFileAttributeView.class && offersDosView) {
                return type.cast(new DosView(path));
            }
            if ((type == AclFileAttributeView.class || type == FileOwnerAttributeView.class) && offersAclView
                    && views.contains("acl")) {
                return type.cast(new AclView(path));
            }
            return null;
        }

        @Override
        public <A extends BasicFileAttributes> A readAttributes(Path path, Class<A> type, LinkOption... options)
                throws IOException {
            if (type == BasicFileAttributes.class || type == PosixFileAttributes.class || type == DosFileAttributes.class) {
                return type.cast(new Attributes(existing(path)));
            }
            throw new UnsupportedOperationException(type.getName());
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
