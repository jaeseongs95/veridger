// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Path;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.FileStoreAttributeView;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Unit tests for per-store and per-path capability probing in {@link FileKind}. */
class FileKindTest {

    @Test
    @DisplayName("FileKind.of(FileStore) prioritizes posix over acl and returns OTHER when neither is supported")
    void ofFileStoreSelectsVolumeCapability() {
        assertThat(FileKind.of(storeWith(Set.of("posix", "acl")))).isEqualTo(FileKind.POSIX);
        assertThat(FileKind.of(storeWith(Set.of("posix")))).isEqualTo(FileKind.POSIX);
        assertThat(FileKind.of(storeWith(Set.of("acl")))).isEqualTo(FileKind.ACL);
        assertThat(FileKind.of(storeWith(Set.of("basic", "dos")))).isEqualTo(FileKind.OTHER);
    }

    @Test
    @DisplayName("FileKind.of(Path) probes existing paths and walks ancestors for not-yet-created paths")
    void ofPathProbesExistingAndFuturePaths(@TempDir Path temp) {
        FileKind expected = FileKind.of(temp);
        assertThat(expected).isIn(FileKind.POSIX, FileKind.ACL, FileKind.OTHER);
        assertThat(FileKind.of(temp.resolve("nested").resolve("missing.txt"))).isEqualTo(expected);
    }

    private static FileStore storeWith(Set<String> views) {
        return new FileStore() {
            @Override
            public String name() {
                return "stub";
            }

            @Override
            public String type() {
                return "stub";
            }

            @Override
            public boolean isReadOnly() {
                return false;
            }

            @Override
            public long getTotalSpace() throws IOException {
                return 0;
            }

            @Override
            public long getUsableSpace() throws IOException {
                return 0;
            }

            @Override
            public long getUnallocatedSpace() throws IOException {
                return 0;
            }

            @Override
            public boolean supportsFileAttributeView(Class<? extends FileAttributeView> type) {
                return false;
            }

            @Override
            public boolean supportsFileAttributeView(String name) {
                return views.contains(name);
            }

            @Override
            public <V extends FileStoreAttributeView> V getFileStoreAttributeView(Class<V> type) {
                return null;
            }

            @Override
            public Object getAttribute(String attribute) throws IOException {
                return null;
            }
        };
    }
}
