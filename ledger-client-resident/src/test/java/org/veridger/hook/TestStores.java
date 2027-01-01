// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.veridger.hook.keys.KeyFileReader;
import java.nio.file.Path;
import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.files.ProcessAccount;
import org.veridger.hook.keys.HostKey;
import org.veridger.hook.keys.HostKeyStore;
import org.veridger.hook.keys.KeyFolder;

/** How the tests open the host key store of a folder and load a key: the one place that knows the shape of the store API. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class TestStores {

    /** The account that owns the key folder: what {@code Main} and {@code ResidentAccountProperties} pass from {@link ProcessAccount}. */
    static final String USER = ProcessAccount.name().orElse("");

    static HostKeyStore open(Path directory) {
        return of(KeyFolder.of(directory), USER);
    }

    /** A store for folder text as the environment variable gives it (it may be relative: the store refuses that). */
    static HostKeyStore at(String first, List<String> more) {
        return of(KeyFolder.of(first, more), USER);
    }

    /** The store as a container assembles it; without an account name the store gets none. */
    static HostKeyStore of(KeyFolder folder, @Nullable String userName) {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(KeyFolder.class, () -> folder);
            if (userName != null) {
                context.registerBean(String.class, () -> userName);
            }
            context.registerBean(KeyFileReader.class);
            context.registerBean(HostKeyStore.class);
            context.refresh();
            return context.getBean(HostKeyStore.class);
        }
    }

    static HostKey load(HostKeyStore store, String server) {
        return store.load(server);
    }
}
