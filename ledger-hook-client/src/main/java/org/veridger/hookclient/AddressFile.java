// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Optional;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/**
 * The address file of the state folder ({@link StateFolder#addressFile}): the resident program writes it when it is ready to
 * answer and removes it when it ends; the light client reads it for every call. Five lines, {@code name=value}. A file that is
 * missing, cut or not in this form is no address at all: the reader treats it as a stale file and never fails on it. How it is
 * replaced and read meanwhile is the matter of {@link StateFile}.
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class AddressFile {

    private static final String PORT = "port";
    private static final String PID = "pid";
    private static final String PROCESS_START = "processStart";
    private static final String BUILD = "build";
    private static final String SECRET = "secret";
    private static final int SECRET_BYTES = 32;

    private final StateFile file;

    /** The address file at this path. */
    public static AddressFile of(Path file) {
        return new AddressFile(StateFile.of(file));
    }

    /** The address in the file, or empty if there is none or the file is not an address file. */
    public Optional<ResidentAddress> read() throws IOException {
        String text = file.read();
        return text == null ? Optional.empty() : parse(text);
    }

    /** Writes the address, replacing the file that was there; the new file is made with the protection of {@code files}. */
    public void write(ResidentAddress address, OwnerOnlyFiles files) throws IOException {
        file.write(PORT + "=" + address.port() + "\n" + PID + "=" + address.pid() + "\n" + PROCESS_START + "="
                + address.processStart() + "\n" + BUILD + "=" + address.build() + "\n" + SECRET + "=" + address.secret()
                + "\n", files);
    }

    /** Removes the file if it still names this process (a newer resident program may have replaced it). */
    public void removeIfOwnedBy(long pid) throws IOException {
        boolean ours = read().map(address -> address.pid() == pid).orElse(false);
        if (ours) {
            file.remove();
        }
    }

    /** Removes the file whatever it holds. */
    public void remove() throws IOException {
        file.remove();
    }

    static Optional<ResidentAddress> parse(String text) {
        String port = null;
        String pid = null;
        String start = null;
        String build = null;
        String secret = null;
        // Scan lines without String.split so warm hook JVM invocations avoid regex Pattern class loading.
        int len = text.length();
        int lineStart = 0;
        while (lineStart <= len) {
            int nl = text.indexOf('\n', lineStart);
            int lineEnd = nl < 0 ? len : nl;
            int at = text.indexOf('=', lineStart);
            if (at >= lineStart && at < lineEnd) {
                String name = text.substring(lineStart, at);
                String value = text.substring(at + 1, lineEnd).strip();
                switch (name) {
                    case PORT -> port = value;
                    case PID -> pid = value;
                    case PROCESS_START -> start = value;
                    case BUILD -> build = value;
                    case SECRET -> secret = value;
                    default -> {
                        // a line of a later version that is not named here is ignored
                    }
                }
            }
            if (nl < 0) {
                break;
            }
            lineStart = nl + 1;
        }
        try {
            if (port == null || pid == null || start == null || build == null || secret == null || build.isEmpty()) {
                return Optional.empty();
            }
            int portNumber = Integer.parseInt(port);
            if (portNumber < 1 || portNumber > 65535 || Base64.getUrlDecoder().decode(secret).length != SECRET_BYTES) {
                return Optional.empty();
            }
            return Optional.of(new ResidentAddress(portNumber, Long.parseLong(pid), Long.parseLong(start), build, secret));
        } catch (IllegalArgumentException malformed) {
            // a number or the secret that is not what the writer makes: a stale or foreign file
            return Optional.empty();
        }
    }
}
