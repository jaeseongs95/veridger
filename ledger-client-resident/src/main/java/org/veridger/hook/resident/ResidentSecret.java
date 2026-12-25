// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import org.veridger.hookclient.ResidentAddress;

/** The secret that a request to the program must know: a new random value of every start, which only the address file holds. */
record ResidentSecret(String value) {

    static ResidentSecret random() {
        return new ResidentSecret(ResidentAddress.newSecret());
    }

    @Override
    public String toString() {
        return "ResidentSecret[<hidden>]";
    }
}
