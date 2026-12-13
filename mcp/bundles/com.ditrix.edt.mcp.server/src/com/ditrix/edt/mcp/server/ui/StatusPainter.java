/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.ui;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Canvas;

/** Measures and paints the status bar at the actual height allocated by the workbench. */
final class StatusPainter
{
    private StatusPainter() { }

    /** Left edge of the text, past the indicator image. */
    private static final int TEXT_X = 18;

    /** Gap between the status text and the counter. */
    private static final int COUNTER_GAP = 4;

    /**
     * Height the canvas actually needs: the painted text, or the indicator when that is taller.
     *
     * @return height in pixels
     */
    static int measureContentHeight(Canvas statusCanvas, Image currentImage, Font font)
    {
        int imageHeight = currentImage != null && !currentImage.isDisposed()
            ? currentImage.getBounds().height : 0;
        GC gc = new GC(statusCanvas);
        try
        {
            if (font != null && !font.isDisposed())
            {
                gc.setFont(font);
            }
            return Math.max(gc.getFontMetrics().getHeight(), imageHeight);
        }
        finally
        {
            gc.dispose();
        }
    }

    /**
     * Paints the whole item: indicator, status text and counter, all centred on the
     * canvas's ACTUAL height so nothing is ever clipped by a short trim.
     *
     * @param event the paint event carrying the GC to draw with
     */
    static void paintStatus(org.eclipse.swt.events.PaintEvent event, Canvas statusCanvas, Font font,
        Image currentImage, StatusLabels labels)
    {
        Rectangle bounds = statusCanvas.getBounds();
        if (bounds.width <= 0 || bounds.height <= 0)
        {
            return;
        }
        GC gc = event.gc;
        gc.setAntialias(SWT.ON);
        gc.setTextAntialias(SWT.ON);
        if (font != null && !font.isDisposed())
        {
            gc.setFont(font);
        }
        int centerY = bounds.height / 2;

        if (currentImage != null && !currentImage.isDisposed())
        {
            Rectangle imageBounds = currentImage.getBounds();
            gc.drawImage(currentImage, 0, centerY - imageBounds.height / 2);
        }

        drawText(gc, statusCanvas, bounds, centerY, labels.statusText, labels.counterText);
    }

    private static void drawText(GC gc, Canvas statusCanvas, Rectangle bounds, int centerY, String statusText,
        String counterText)
    {
        gc.setForeground(statusCanvas.getForeground());

        // The counter is measured and reserved FIRST. The width hint is a request, not a
        // promise, and the status can outgrow it on its own (a long tool name, a larger UI
        // font, display scaling) - so whatever has to give way is the status, never the
        // counter that the item exists to show.
        Point counterExtent = gc.textExtent(counterText == null ? "" : counterText); //$NON-NLS-1$
        int counterWidth = counterText == null || counterText.isEmpty() ? 0 : counterExtent.x;
        String status = StatusTextLayout.elide(statusText,
            StatusTextLayout.statusRoom(bounds.width, TEXT_X, COUNTER_GAP, counterWidth),
            text -> gc.textExtent(text).x);

        Point statusExtent = gc.textExtent(status);
        gc.drawText(status, TEXT_X, centerY - statusExtent.y / 2, SWT.DRAW_TRANSPARENT);

        if (counterWidth > 0)
        {
            gc.drawText(counterText, StatusTextLayout.counterX(TEXT_X, statusExtent.x,
                COUNTER_GAP, counterWidth, bounds.width), centerY - counterExtent.y / 2,
                SWT.DRAW_TRANSPARENT);
        }
    }
}
