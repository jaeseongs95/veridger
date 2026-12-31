// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * One file of the deployment as text.
 *
 * @param path     where the file belongs, absolute and with {@code /} (for example {@code /etc/systemd/system/x.service}); the
 *                 writer puts it below its root
 * @param content  the whole text: line ends are {@code \n}, and it ends with one
 * @param encoding how the program that reads the file decodes it
 */
public record RenderedFile(String path, String content, Charset encoding) {

    /** A file that is read as UTF-8, as the settings and the service definitions are. */
    public RenderedFile(String path, String content) {
        this(path, content, StandardCharsets.UTF_8);
    }
}
