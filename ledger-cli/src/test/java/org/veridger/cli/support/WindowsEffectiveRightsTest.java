// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.foreign.Arena;
import java.lang.foreign.MemoryLayout.PathElement;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The structure that {@link WindowsEffectiveRights} hands to Windows. These tests link no native function, so they run on every host.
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
        boolean wide = ValueLayout.ADDRESS.byteSize() == Long.BYTES;
        long size = wide ? 32 : 20;
        long nameOffset = wide ? 24 : 16;

        assertThat(WindowsEffectiveRights.TRUSTEE_LAYOUT.byteSize()).as(TRUSTEE_W).isEqualTo(size);
        assertThat(WindowsEffectiveRights.TRUSTEE_LAYOUT.byteAlignment()).isEqualTo(ValueLayout.ADDRESS.byteAlignment());
        assertThat(WindowsEffectiveRights.TRUSTEE_LAYOUT.byteOffset(PathElement.groupElement("pMultipleTrustee"))).isZero();
        assertThat(WindowsEffectiveRights.TRUSTEE_LAYOUT.byteOffset(PathElement.groupElement("MultipleTrusteeOperation")))
                .isEqualTo(ValueLayout.ADDRESS.byteSize());
        assertThat(WindowsEffectiveRights.TRUSTEE_LAYOUT.byteOffset(PathElement.groupElement("TrusteeForm")))
                .isEqualTo(ValueLayout.ADDRESS.byteSize() + Integer.BYTES);
        assertThat(WindowsEffectiveRights.TRUSTEE_LAYOUT.byteOffset(PathElement.groupElement("TrusteeType")))
                .isEqualTo(ValueLayout.ADDRESS.byteSize() + 2L * Integer.BYTES);
        assertThat(WindowsEffectiveRights.TRUSTEE_LAYOUT.byteOffset(PathElement.groupElement("ptstrName"))).isEqualTo(nameOffset);
    }

    @Test
    @DisplayName("I0129-19: the buffer allocated for a TRUSTEE_W has the size of the layout, starts at an address aligned for a pointer and is zeroed")
    void trusteeBufferIsSizedAndAligned() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment trustee = arena.allocate(WindowsEffectiveRights.TRUSTEE_LAYOUT);

            assertThat(trustee.byteSize()).isEqualTo(WindowsEffectiveRights.TRUSTEE_LAYOUT.byteSize());
            assertThat(trustee.address() % WindowsEffectiveRights.TRUSTEE_LAYOUT.byteAlignment()).isZero();
            assertThat(trustee.toArray(ValueLayout.JAVA_BYTE)).containsOnly((byte) 0);
        }
    }
}
