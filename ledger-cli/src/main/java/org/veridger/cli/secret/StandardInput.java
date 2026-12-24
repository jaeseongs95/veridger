// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.secret;

import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.InputStream;

import lombok.Getter;
import org.springframework.stereotype.Component;

/**
 * The standard input of the process, and the only class that touches it (an architecture rule says so). It is read without a
 * buffer of its own: {@code System.in} would read ahead and take lines that belong to the next command of an installation
 * that gives several secrets on one input, so the stream is a {@link FileInputStream} of {@link FileDescriptor#in} and a
 * read takes the bytes asked for and no more. Nothing reads it unless the command line has {@code --stdin}. A test plays the
 * input with a {@link StandardInput} whose {@link #stream()} answers a stream of its own.
 */
@Component
public class StandardInput {

    /** The input. It is never closed by the program. */
    @Getter
    private final InputStream stream = ofProcess();

    /** The standard input of the process, also for the code that runs before the application context exists. */
    public static InputStream ofProcess() {
        return new FileInputStream(FileDescriptor.in);
    }
}
