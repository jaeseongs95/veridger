// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.cli.support.WindowsEffectiveRights.TrusteeW;

/**
 * The structure that {@link WindowsEffectiveRights} hands to Windows. These tests link no Windows API function, so they run on every
 * host.
 */
class WindowsEffectiveRightsTest {

    private static final String TRUSTEE_W = "https://learn.microsoft.com/en-us/windows/win32/api/accctrl/ns-accctrl-trustee_w";

    @Test
    @DisplayName("I0129-18: the layout of TRUSTEE_W is 32 bytes with 64-bit pointers and 20 bytes with 32-bit pointers, and ptstrName follows the padding")
    void trusteeLayoutHasTheSizeOfTheWindowsStructure() {
        // TRUSTEE_W (see TRUSTEE_W): PTRUSTEE_W pMultipleTrustee, three int enumerations, LPWSTR ptstrName, in this order.
        // 64-bit pointers: pMultipleTrustee 0..8, the ints at 8, 12 and 16 (to 20), 4 bytes of padding up to the 8-byte alignment of
        // a pointer, ptstrName at 24..32: 32 bytes. 32-bit pointers: pMultipleTrustee 0..4, the ints at 4, 8 and 12 (to 16), ptstrName
        // at 16..20, no padding: 20 bytes.
        boolean wide = Native.POINTER_SIZE == Long.BYTES;
        int size = wide ? 32 : 20;
        int nameOffset = wide ? 24 : 16;
        TrusteeW trustee = new TrusteeW();

        assertThat(trustee.size()).as(TRUSTEE_W).isEqualTo(size);
        assertThat(trustee.offsetOf("pMultipleTrustee")).isZero();
        assertThat(trustee.offsetOf("multipleTrusteeOperation")).isEqualTo(Native.POINTER_SIZE);
        assertThat(trustee.offsetOf("trusteeForm")).isEqualTo(Native.POINTER_SIZE + Integer.BYTES);
        assertThat(trustee.offsetOf("trusteeType")).isEqualTo(Native.POINTER_SIZE + 2 * Integer.BYTES);
        assertThat(trustee.offsetOf("ptstrName")).isEqualTo(nameOffset);
    }

    @Test
    @DisplayName("I0129-19: the buffer allocated for a TRUSTEE_W has the size of the structure, starts at an address aligned for a pointer and is zeroed")
    void trusteeBufferIsSizedAndAligned() {
        TrusteeW trustee = new TrusteeW();
        Pointer pointer = trustee.getPointer();
        int expectedSize = Native.POINTER_SIZE == Long.BYTES ? 32 : 20;

        assertThat(trustee.size()).isEqualTo(expectedSize);
        assertThat(Pointer.nativeValue(pointer) % Native.POINTER_SIZE).isZero();
        assertThat(pointer.getByteArray(0, expectedSize)).containsOnly((byte) 0);
        assertThat(trustee.pMultipleTrustee).isNull();
        assertThat(trustee.multipleTrusteeOperation).isZero();
        assertThat(trustee.trusteeForm).isZero();
        assertThat(trustee.trusteeType).isZero();
        assertThat(trustee.ptstrName).isNull();
    }
}
