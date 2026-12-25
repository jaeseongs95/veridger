// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.CRC32;

/**
 * The program file of the resident hook program, {@code ledger-hook-resident.jar}, and its build: the identity that tells a
 * resident program of one release from another. The file lies next to the light client in the plugin folder and inside
 * {@code ledger-cli.jar}; the same file has the same build in both, wherever it lies and whenever it was written there. The build
 * is the protocol number, the size of the file and the checksum of its last bytes: a jar ends with the directory of its entries,
 * which has the checksum of each, so another content is another build, and the light client, which reads the build for every call,
 * does not read the whole file.
 *
 * @param file  the program file
 * @param build the identity of the file
 */
public record ResidentJar(Path file, String build) {

    /** The file name of the resident program. */
    public static final String FILE_NAME = "ledger-hook-resident.jar";

    /** The number of the wire protocol: a client and a program that differ in it must not talk, so it is part of the build. */
    static final int PROTOCOL = 1;

    /** The bytes at the end of the file that the checksum covers, far more than the directory of the jar takes. */
    static final int END_BYTES = 1024 * 1024;

    /** The program file that lies in the folder of the client jar. */
    public static ResidentJar besideClient(Path clientJar) throws IOException {
        return of(clientJar.resolveSibling(FILE_NAME));
    }

    /** This program file. */
    static ResidentJar of(Path file) throws IOException {
        try (SeekableByteChannel bytes = Files.newByteChannel(file)) {
            long size = bytes.size();
            ByteBuffer end = ByteBuffer.allocate((int) Math.min(size, END_BYTES));
            bytes.position(size - end.capacity());
            int read = 0;
            while (end.hasRemaining() && read >= 0) {
                read = bytes.read(end);
            }
            CRC32 checksum = new CRC32();
            checksum.update(end.flip());
            return new ResidentJar(file, PROTOCOL + "-" + size + "-" + Long.toHexString(checksum.getValue()));
        }
    }
}
