// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The drawing of {@link ProductIcon}. */
@VeridgerKind("UNIT")
class ProductIconTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7916")
    @ParameterizedTest
    @ValueSource(ints = {16, 20, 24, 28, 32, 40, 48, 64})
    @DisplayName("the icon has a drawing of its own for each scale of the screen: the white book on the blue tile, with free corners, and with lines of whole pixels, which are as white in the smallest icon as in the largest")
    void drawnForEachScale(int pixels) {
        assertThat(ProductIcon.image().getResolutionVariant(pixels, pixels)).isInstanceOfSatisfying(BufferedImage.class, icon -> {
            assertThat(icon.getWidth()).isEqualTo(pixels);
            assertThat(icon.getHeight()).isEqualTo(pixels);
            assertThat(icon.getRGB(0, 0) >>> 24).as("the corner").isLessThan(0x40);
            assertThat(icon.getRGB(pixels / 2, pixels / 2)).as("the cover of the book").isEqualTo(0xff3e4cb8);
            assertThat(red(icon, pixels * 8 / 32, pixels / 2)).as("the back of the book").isGreaterThan(0xf0);
            assertThat(red(icon, pixels / 2, pixels * 6 / 32)).as("the upper edge of the book").isGreaterThan(0xf0);
            assertThat(red(icon, pixels - 1 - pixels * 8 / 32, pixels / 2)).as("the open side of the book").isGreaterThan(0xf0);
        });
    }

    /** How white a pixel is: the tile has 0x3e of red. */
    private static int red(BufferedImage icon, int x, int y) {
        return icon.getRGB(x, y) >> 16 & 0xff;
    }
}
