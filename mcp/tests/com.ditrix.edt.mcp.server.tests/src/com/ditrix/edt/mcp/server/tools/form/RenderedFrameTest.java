// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.form;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;

import org.eclipse.swt.graphics.Rectangle;
import org.junit.Test;

/** The crop by the platform's border, and the frames that must never pass as an image. */
public class RenderedFrameTest
{
    static final int BACK = 0xFFFFFF;

    /** A form of that size at the top left of a white frame, with the two-pixel border and the shadow. */
    static RenderedFrame formIn(int width, int height, int formWidth, int formHeight, int color)
    {
        int[] rgb = new int[width * height];
        Arrays.fill(rgb, BACK);
        fill(rgb, width, height, 3, 3, formWidth + 5, formHeight + 5, 0x3F3F3F);
        fill(rgb, width, height, 0, 0, formWidth + 2, formHeight + 2, 0);
        fill(rgb, width, height, 0, 0, formWidth, formHeight, color);
        return new RenderedFrame(width, height, rgb);
    }

    static void fill(int[] rgb, int width, int height, int left, int top, int right, int bottom, int color)
    {
        for (int y = top; y < Math.min(bottom, height); y++)
        {
            for (int x = left; x < Math.min(right, width); x++)
            {
                rgb[y * width + x] = color;
            }
        }
    }

    @Test
    public void theBorderGivesTheFormSize()
    {
        RenderedFrame frame = formIn(100, 80, 60, 40, 0xBFCDDB);
        assertEquals(new Rectangle(0, 0, 60, 40), frame.borderedForm());
        RenderedFrame form = frame.crop(frame.borderedForm());
        assertEquals(60, form.width());
        assertEquals(40, form.height());
        assertTrue("the crop keeps neither border nor background", form.isBlank());
    }

    @Test
    public void blackContentTouchingTheEdgesIsNotTheBorder()
    {
        int[] rgb = new int[100 * 80];
        RenderedFrame source = formIn(100, 80, 60, 40, 0xBFCDDB);
        for (int y = 0; y < 80; y++)
        {
            for (int x = 0; x < 100; x++)
            {
                rgb[y * 100 + x] = source.toImageData().getPixel(x, y);
            }
        }
        fill(rgb, 100, 80, 0, 10, 30, 12, 0);  // a black line from the left edge
        fill(rgb, 100, 80, 50, 0, 51, 20, 0);  // a black line from the top edge
        assertEquals(new Rectangle(0, 0, 60, 40), new RenderedFrame(100, 80, rgb).borderedForm());
    }

    @Test
    public void aCutFormHasNoArea()
    {
        RenderedFrame wide = formIn(100, 80, 200, 40, 0xBFCDDB);
        assertNull(wide.borderedForm());
        assertFalse(wide.showsRightEdge());
        assertTrue(wide.showsBottomEdge());
        RenderedFrame tall = formIn(100, 80, 60, 200, 0xBFCDDB);
        assertNull(tall.borderedForm());
        assertTrue(tall.showsRightEdge());
        assertFalse(tall.showsBottomEdge());
        assertNull(formIn(100, 80, 200, 200, 0xBFCDDB).borderedForm());
    }

    /** A window grown before its new area is painted: the old viewport surrounded by black is no form. */
    @Test
    public void anUnpaintedRestIsNotTheBorder()
    {
        int[] rgb = new int[100 * 80];
        fill(rgb, 100, 80, 0, 0, 50, 30, 0xBFCDDB);
        assertNull(new RenderedFrame(100, 80, rgb).borderedForm());
    }

    @Test
    public void oneColourIsBlank()
    {
        assertTrue(new RenderedFrame(10, 10, new int[100]).isBlank());
        int[] white = new int[100];
        Arrays.fill(white, BACK);
        assertTrue(new RenderedFrame(10, 10, white).isBlank());
        white[99] = 1;
        assertFalse(new RenderedFrame(10, 10, white).isBlank());
    }

    @Test
    public void imageDataKeepsEveryPixel()
    {
        RenderedFrame frame = new RenderedFrame(2, 2, new int[] { 0xFF0000, 0x00FF00, 0x0000FF, 0x123456 });
        assertTrue(RenderedFrame.of(frame.toImageData()).sameAs(frame));
    }
}
