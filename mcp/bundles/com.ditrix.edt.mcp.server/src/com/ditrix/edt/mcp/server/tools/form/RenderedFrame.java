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
    private static final int BLACK = 0;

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

    /**
     * The form inside the frame. EDT draws the form at the top left, closed by a black line on its
     * right and one below it, with a shadow outside them.
     *
     * @return the area up to those lines, or {@code null} when they are not both inside the frame
     */
    Rectangle borderedForm()
    {
        for (int y = height - 2; y > 0; y--)
        {
            int run = blackRun(y);
            if (closesForm(y, run))
            {
                int bottom = y;
                while (closesForm(bottom - 1, run))
                {
                    bottom--;
                }
                int right = run - 1;
                while (right > 0 && blackColumn(right - 1, bottom))
                {
                    right--;
                }
                return right > 0 && bottom > 0 ? new Rectangle(0, 0, right, bottom) : null;
            }
        }
        return null;
    }

    /** A line below the form reaches column {@code run - 1}, which is black from the top, and ends inside the frame. */
    private boolean closesForm(int y, int run)
    {
        return y > 0 && run > 1 && run < width && blackRun(y) == run && blackColumn(run - 1, y);
    }

    /** Whether the right edge of the form is inside the frame, even when its bottom is not. */
    boolean showsRightEdge()
    {
        for (int x = 1; x < width - 1; x++)
        {
            if (blackColumn(x, height / 2))
            {
                return true;
            }
        }
        return false;
    }

    /** Whether the bottom edge of the form is inside the frame, even when its right edge is not. */
    boolean showsBottomEdge()
    {
        for (int y = 1; y < height - 1; y++)
        {
            if (blackRun(y) > width / 2)
            {
                return true;
            }
        }
        return false;
    }

    private int blackRun(int y)
    {
        int start = y * width;
        int x = 0;
        while (x < width && rgb[start + x] == BLACK)
        {
            x++;
        }
        return x;
    }

    private boolean blackColumn(int x, int rows)
    {
        for (int y = 0; y < rows; y++)
        {
            if (rgb[y * width + x] != BLACK)
            {
                return false;
            }
        }
        return true;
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
