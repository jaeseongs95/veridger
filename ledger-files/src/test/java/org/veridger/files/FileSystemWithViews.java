// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.WatchService;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.attribute.UserPrincipalNotFoundException;
import java.nio.file.spi.FileSystemProvider;
import java.util.Map;
import java.util.Set;

/**
 * The file system of the test host with the attribute views and the accounts of a Windows one ({@code acl}, {@code dos}), so that
 * the choice of that kind is tested on every host. Everything else is the host's. The views of each kind of file system are
 * also what a test gives to a file system in memory.
 */
final class FileSystemWithViews extends FileSystem {

    static final Set<String> LINUX = Set.of("basic", "posix", "unix", "owner", "dos", "user");
    static final Set<String> WINDOWS = Set.of("basic", "dos", "acl", "owner", "user");
    static final Set<String> NEITHER = Set.of("basic");

    private final FileSystem delegate = FilesFixtures.HOST;
    private final UserPrincipalLookupService lookup;

    /** The accounts of this file system are these (by name): the lookup of any other name is refused. */
    FileSystemWithViews(Map<String, UserPrincipal> accounts) {
        this.lookup = new UserPrincipalLookupService() {
            @Override
            public UserPrincipal lookupPrincipalByName(String name) throws IOException {
                UserPrincipal found = accounts.get(name);
                if (found == null) {
                    throw new UserPrincipalNotFoundException(name);
                }
                return found;
            }

            @Override
            public GroupPrincipal lookupPrincipalByGroupName(String group) throws IOException {
                throw new UserPrincipalNotFoundException(group);
            }
        };
    }

    @Override
    public Set<String> supportedFileAttributeViews() {
        return WINDOWS;
    }

    @Override
    public FileSystemProvider provider() {
        return delegate.provider();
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
    public Path getPath(String first, String... more) {
        return delegate.getPath(first, more);
    }

    @Override
    public PathMatcher getPathMatcher(String syntaxAndPattern) {
        return delegate.getPathMatcher(syntaxAndPattern);
    }

    @Override
    public UserPrincipalLookupService getUserPrincipalLookupService() {
        return lookup;
    }

    @Override
    public WatchService newWatchService() throws IOException {
        return delegate.newWatchService();
    }
}
