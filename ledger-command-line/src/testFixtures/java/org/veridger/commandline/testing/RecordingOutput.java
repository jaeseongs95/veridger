// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline.testing;

import java.util.ArrayList;
import java.util.List;
import org.veridger.commandline.CliOutput;

/** Test double for the single console output target. */
public final class RecordingOutput implements CliOutput {

    private final List<String> info = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();

    @Override
    public void info(String text) {
        info.add(text);
    }

    @Override
    public void warn(String text) {
        warnings.add(text);
    }

    public List<String> warnings() {
        return List.copyOf(warnings);
    }

    public String info() {
        return String.join("\n", info);
    }
}
