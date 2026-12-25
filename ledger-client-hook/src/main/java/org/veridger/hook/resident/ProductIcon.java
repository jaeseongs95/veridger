// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BaseMultiResolutionImage;
import java.awt.image.BufferedImage;
import java.util.stream.IntStream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The icon of the product, the same drawing as {@code favicon.svg} of the admin web: a white book on a blue tile, which a light and
 * a dark taskbar both show. It is drawn for each size that a screen asks for, because a scaled icon of this size is blurred.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ProductIcon {

    /** The size of an icon of the notification area in pixels, for a screen at 100, 125, 150, 175, 200, 250, 300 and 400 percent. */
    private static final int[] SIZES = {16, 20, 24, 28, 32, 40, 48, 64};
    /** The side of the drawing; every number below is a length in it. */
    private static final double SIDE = 32;
    private static final Color TILE = new Color(0x3e4cb8);

    /** The icon in all sizes; the first is the size at 100 percent. */
    static BaseMultiResolutionImage image() {
        return new BaseMultiResolutionImage(IntStream.of(SIZES).mapToObj(ProductIcon::drawn).toArray(Image[]::new));
    }

    private static BufferedImage drawn(int pixels) {
        BufferedImage image = new BufferedImage(pixels, pixels, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            graphics.scale(pixels / SIDE, pixels / SIDE);
            graphics.setColor(TILE);
            graphics.fill(new RoundRectangle2D.Double(0, 0, SIDE, SIDE, 14, 14));
            graphics.setColor(Color.WHITE);
            graphics.setStroke(new BasicStroke(2.25f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            graphics.draw(book());
        } finally {
            graphics.dispose();
        }
        return image;
    }

    /** The cover with its back at the left, and the pages below it. */
    private static Path2D book() {
        Path2D book = new Path2D.Double();
        book.moveTo(8, 23.5);
        book.append(new Arc2D.Double(8, 6, 5, 5, 180, -90, Arc2D.OPEN), true);
        book.lineTo(24, 6);
        book.lineTo(24, 26);
        book.append(new Arc2D.Double(8, 21, 5, 5, -90, -180, Arc2D.OPEN), true);
        book.lineTo(24, 21);
        return book;
    }
}
