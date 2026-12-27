// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.util.unit.DataSize;
import org.veridger.application.attachment.AttachmentProperties;

/** The settings record of the attachments as the tests build it by hand: the defaults of the design, section 3.1, for what is not named. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class AttachmentSettings {

    /** The defaults with these folders and this active key. */
    public static AttachmentProperties properties(Path directory, Path keyDirectory, @Nullable String activeKeyId) {
        return new AttachmentProperties(directory, keyDirectory, activeKeyId, DataSize.ofMegabytes(64),
                DataSize.ofMegabytes(512), DataSize.ofGigabytes(10), DataSize.ofMegabytes(64), Duration.ofMinutes(10), Duration.ofHours(24),
                Duration.ofMinutes(1), List.of());
    }
}
