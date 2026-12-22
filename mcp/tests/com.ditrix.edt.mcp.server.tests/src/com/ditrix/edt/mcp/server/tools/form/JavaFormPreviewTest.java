// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.form;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.internal.DPIUtil;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** The painted control as an image, on a control of the test. */
public class JavaFormPreviewTest
{
    private static final int MARK = 0x800000;

    private final AtomicInteger paints = new AtomicInteger();
    private Display display;
    private boolean ownsDisplay;
    private Shell shell;
    private Canvas control;

    @Before
    public void setUp()
    {
        assumeTrue("The preview is captured on Windows only", SWT.getPlatform().equals("win32")); //$NON-NLS-1$ //$NON-NLS-2$
        display = Display.getCurrent();
        ownsDisplay = display == null;
        if (ownsDisplay)
        {
            display = new Display();
        }
        shell = new Shell(display);
        control = new Canvas(shell, SWT.NONE);
        control.addListener(SWT.Paint, event -> {
            paints.incrementAndGet();
            event.gc.setBackground(display.getSystemColor(SWT.COLOR_DARK_RED));
            event.gc.fillRectangle(event.width - 20, event.height - 20, 20, 20);
        });
    }

    @After
    public void tearDown()
    {
        if (shell != null)
        {
            shell.dispose();
        }
        if (ownsDisplay)
        {
            display.dispose();
        }
    }

    @Test
    public void theImageHoldsTheWholeControlAtEveryZoom()
    {
        for (int zoom : new int[] { 100, 125, 150, 175, 200 })
        {
            AtomicReference<RenderedFrame> painted = new AtomicReference<>();
            DPIUtil.runWithAutoScaleValue(Integer.toString(zoom), () -> {
                control.setSize(200, 100);
                painted.set(JavaFormPreview.paint(control, zoom));
            });
            RenderedFrame frame = painted.get();
            assertEquals("width at " + zoom, 200 * zoom / 100, frame.width()); //$NON-NLS-1$
            assertEquals("height at " + zoom, 100 * zoom / 100, frame.height()); //$NON-NLS-1$
            ImageData image = frame.toImageData();
            assertEquals("the far corner at " + zoom, MARK, //$NON-NLS-1$
                image.getPixel(frame.width() - 5, frame.height() - 5));
            assertTrue("only the corner is marked at " + zoom, //$NON-NLS-1$
                image.getPixel(frame.width() - 25 * zoom / 100, frame.height() - 5) != MARK);
        }
    }

    @Test
    public void anOversizedControlIsRefusedBeforeItIsPainted()
    {
        assertRefused(9000, 10, 100, "8192x10"); //$NON-NLS-1$
        assertRefused(10, 5000, 200, "20x8192"); //$NON-NLS-1$
        assertRefused(8000, 8000, 100, "8000x5000"); //$NON-NLS-1$
    }

    private void assertRefused(int width, int height, int zoom, String most)
    {
        control.setSize(width, height);
        assertEquals(width, control.getSize().x);
        assertEquals(height, control.getSize().y);
        String refusal = assertThrows(RuntimeException.class, () -> JavaFormPreview.paint(control, zoom)).getMessage();
        assertTrue(refusal, refusal.contains("does not fit " + most + " pixels, and a cut image is not returned")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, paints.get());
    }
}
