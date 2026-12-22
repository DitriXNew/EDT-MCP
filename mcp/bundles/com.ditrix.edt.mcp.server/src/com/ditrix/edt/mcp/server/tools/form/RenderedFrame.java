// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.form;

import java.util.Arrays;

import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.PaletteData;
import org.eclipse.swt.graphics.Rectangle;

/** Pixels read from a form preview, as 0xRRGGBB. */
final class RenderedFrame
{
    private static final int BACKGROUND = 0xFFFFFF;
    private static final int OUTLINE = 0x1E90FF;
    /** What EDT draws to the right of a form and below it, from the form outwards. */
    private static final int[] BORDER = { 0, 0, 0x3F3F3F, 0x555555, 0x7F7F7F };
    private static final int LINE = 2;
    /** The shadow starts lower than the form, and its first pixels blend into the background. */
    private static final int SHADOW_START = 4;

    private final int width;
    private final int height;
    private final int[] rgb;

    RenderedFrame(int width, int height, int[] rgb)
    {
        this.width = width;
        this.height = height;
        this.rgb = rgb;
    }

    int width()
    {
        return width;
    }

    int height()
    {
        return height;
    }

    /** One colour everywhere: nothing is painted yet, or the window is hidden. */
    boolean isBlank()
    {
        return Arrays.stream(rgb).allMatch(pixel -> pixel == rgb[0]);
    }

    boolean sameAs(RenderedFrame other)
    {
        return other != null && width == other.width && height == other.height && Arrays.equals(rgb, other.rgb);
    }

    /** The outline of the selected form itself: an unbroken line along all four edges. */
    boolean isOutlined()
    {
        for (int x = 0; x < width; x++)
        {
            if (at(x, 0) != OUTLINE || at(x, height - 1) != OUTLINE)
            {
                return false;
            }
        }
        for (int y = 0; y < height; y++)
        {
            if (at(0, y) != OUTLINE || at(width - 1, y) != OUTLINE)
            {
                return false;
            }
        }
        return true;
    }

    /**
     * The form inside the frame. EDT draws the form at the top left, closes it with a border and a shadow,
     * and leaves the rest empty; a viewport that cuts the form shows scrollbars there instead. So the border
     * is the last thing painted in both directions, and it is recognized as a whole.
     *
     * @return the area without the border, or {@code null} when the frame does not show the complete border
     */
    Rectangle borderedForm()
    {
        int right = lastPaintedColumn() + 1 - BORDER.length;
        int bottom = lastPaintedRow() + 1 - BORDER.length;
        if (right <= 0 || bottom <= 0)
        {
            return null;
        }
        for (int y = 0; y < bottom; y++)
        {
            if (!closesRow(right, y))
            {
                return null;
            }
        }
        for (int x = 0; x < right; x++)
        {
            if (!closesColumn(x, bottom))
            {
                return null;
            }
        }
        return new Rectangle(0, 0, right, bottom);
    }

    private int lastPaintedColumn()
    {
        int last = -1;
        for (int y = 0; y < height; y++)
        {
            int x = width - 1;
            while (x > last && at(x, y) == BACKGROUND)
            {
                x--;
            }
            last = x;
        }
        return last;
    }

    private int lastPaintedRow()
    {
        int last = rgb.length - 1;
        while (last >= 0 && rgb[last] == BACKGROUND)
        {
            last--;
        }
        return last < 0 ? -1 : last / width;
    }

    private boolean closesRow(int x, int y)
    {
        for (int i = 0; i < (y < SHADOW_START ? LINE : BORDER.length); i++)
        {
            if (at(x + i, y) != BORDER[i])
            {
                return false;
            }
        }
        return true;
    }

    private boolean closesColumn(int x, int y)
    {
        for (int i = 0; i < (x < SHADOW_START ? LINE : BORDER.length); i++)
        {
            if (at(x, y + i) != BORDER[i])
            {
                return false;
            }
        }
        return true;
    }

    /** Whether the right border shows halfway down: more width is not needed. Only a hint which way to grow. */
    boolean showsRightEdge()
    {
        for (int x = 1; x <= width - BORDER.length; x++)
        {
            if (closesRow(x, height / 2))
            {
                return true;
            }
        }
        return false;
    }

    /** Whether the bottom border shows halfway across: more height is not needed. */
    boolean showsBottomEdge()
    {
        for (int y = 1; y <= height - BORDER.length; y++)
        {
            if (closesColumn(width / 2, y))
            {
                return true;
            }
        }
        return false;
    }

    private int at(int x, int y)
    {
        return rgb[y * width + x];
    }

    RenderedFrame crop(Rectangle area)
    {
        int[] part = new int[area.width * area.height];
        for (int y = 0; y < area.height; y++)
        {
            System.arraycopy(rgb, (area.y + y) * width + area.x, part, y * area.width, area.width);
        }
        return new RenderedFrame(area.width, area.height, part);
    }

    ImageData toImageData()
    {
        ImageData image = new ImageData(width, height, 24, new PaletteData(0xFF0000, 0xFF00, 0xFF));
        for (int y = 0; y < height; y++)
        {
            image.setPixels(0, y, width, rgb, y * width);
        }
        return image;
    }

    static RenderedFrame of(ImageData image)
    {
        int[] rgb = new int[image.width * image.height];
        int[] row = new int[image.width];
        for (int y = 0; y < image.height; y++)
        {
            image.getPixels(0, y, image.width, row, 0);
            for (int x = 0; x < image.width; x++)
            {
                var color = image.palette.getRGB(row[x]);
                rgb[y * image.width + x] = color.red << 16 | color.green << 8 | color.blue;
            }
        }
        return new RenderedFrame(image.width, image.height, rgb);
    }
}
