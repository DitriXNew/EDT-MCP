/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.ui;

import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.widgets.Display;

/** Transparent indicator images for the workbench status item. */
final class StatusImages
{
    private StatusImages() { }

    /**
     * Creates a circle image with transparent background.
     */
    static Image createCircleImage(Display display, int r, int g, int b, int borderR, int borderG, int borderB)
    {
        int size = 12;

        // Create image data with alpha channel for transparency
        org.eclipse.swt.graphics.ImageData imageData = new org.eclipse.swt.graphics.ImageData(size, size, 24,
            new org.eclipse.swt.graphics.PaletteData(0xFF0000, 0x00FF00, 0x0000FF));

        // Set transparent pixel (using magenta as transparent color)
        imageData.transparentPixel = imageData.palette.getPixel(new org.eclipse.swt.graphics.RGB(255, 0, 255));

        // Fill with transparent color first
        for (int y = 0; y < size; y++)
        {
            for (int x = 0; x < size; x++)
            {
                imageData.setPixel(x, y, imageData.transparentPixel);
            }
        }

        // Draw filled circle
        int centerX = size / 2;
        int centerY = size / 2;
        int radius = (size / 2) - 1;

        for (int y = 0; y < size; y++)
        {
            for (int x = 0; x < size; x++)
            {
                double dx = (double)x - centerX;
                double dy = (double)y - centerY;
                double distance = Math.sqrt(dx * dx + dy * dy);
                if (distance <= radius - 0.5)
                {
                    // Inside circle - fill color
                    imageData.setPixel(x, y, imageData.palette.getPixel(new org.eclipse.swt.graphics.RGB(r, g, b)));
                }
                else if (distance <= radius + 0.5)
                {
                    // Border
                    imageData.setPixel(x, y, imageData.palette.getPixel(new org.eclipse.swt.graphics.RGB(borderR, borderG, borderB)));
                }
                // else: stays transparent
            }
        }

        return new Image(display, imageData);
    }

    static void dispose(Image image)
    {
        if (image != null && !image.isDisposed())
        {
            image.dispose();
        }
    }
}
