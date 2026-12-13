/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.ui;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.menus.WorkbenchWindowControlContribution;

import com.ditrix.edt.mcp.server.execution.ServerAccess;
import com.ditrix.edt.mcp.server.execution.ServerRuntime;
import com.ditrix.edt.mcp.server.transport.TransportStatus;

/**
 * Status bar contribution showing MCP server status.
 * Displays a colored circle (grey=stopped, green=running, yellow=executing), "MCP" text and request counter [N].
 * When a tool is executing, shows tool name and blinks yellow.
 * Click on circle shows popup menu with Start/Stop/Restart options.
 */
public class McpStatusContribution extends WorkbenchWindowControlContribution
{
    /**
     * Width reserved for the item. The trim allocates it once at creation, so it has to
     * fit the widest state: a long tool name while a call runs, plus the counter.
     */
    private static final int CANVAS_WIDTH_HINT = 200;

    /** Update interval in milliseconds for status refresh and blinking effect */
    private static final int STATUS_UPDATE_INTERVAL_MS = 500;

    /** Font size scaling factor for status bar text */
    private static final double FONT_SIZE_SCALE = 0.9;

    private Composite container;

    /**
     * The whole item is ONE canvas, painted against its real height.
     * <p>
     * Labels were used here before and clipped: a label demands the height of its font,
     * and the workbench trim hands out whatever height it has, so the text was cut off
     * (and negative layout margins only made it worse). Painting centres everything on
     * {@code bounds.height} instead, which fits any trim.
     */
    private Canvas statusCanvas;

    /** Painted state: the indicator image, the status text and the counter text. */
    private Image currentImage;
    private final StatusLabels labels = new StatusLabels();
    private final StatusMenu menu = new StatusMenu(() -> container, this::updateStatus);
    private Font font;

    private Image greenImage;
    private Image greyImage;
    private Image yellowImage;

    /** For blinking effect during tool execution */
    private boolean blinkState = false;

    private volatile boolean disposed = false;
    private Thread updateThread;

    @Override
    protected Control createControl(Composite parent)
    {
        container = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 2;
        // All vertical margins are zero and the canvas fills what is left, so the item
        // adapts to the trim's height instead of demanding one. They used to be NEGATIVE
        // (-5 top and bottom, plus another -5 at the bottom), which shrank the computed
        // height below what the content needs and clipped it.
        layout.marginHeight = 0;
        layout.marginTop = 0;
        layout.marginBottom = 0;
        layout.verticalSpacing = 0;
        container.setLayout(layout);

        createStatusImages(parent.getDisplay());
        currentImage = greyImage;

        statusCanvas = new Canvas(container, SWT.NONE);
        GridData canvasGd = new GridData(SWT.FILL, SWT.FILL, true, true);
        canvasGd.widthHint = CANVAS_WIDTH_HINT;
        statusCanvas.setLayoutData(canvasGd);

        // Font first: the paint routine measures text with it.
        Font originalFont = statusCanvas.getFont();
        FontData fontData = originalFont.getFontData()[0];
        fontData.setHeight((int)(fontData.getHeight() * FONT_SIZE_SCALE));
        font = new Font(originalFont.getDevice(), fontData);
        statusCanvas.setFont(font);

        // An empty Canvas has nothing to compute a preferred size from, so SWT answers with
        // its default 64x64 - and the trim would size the whole status bar to that. Ask for
        // exactly what is painted instead: the taller of the text and the indicator.
        canvasGd.heightHint = StatusPainter.measureContentHeight(statusCanvas, currentImage, font);

        statusCanvas.addPaintListener(event -> StatusPainter.paintStatus(event, statusCanvas, font, currentImage, labels));

        menu.attach(statusCanvas);

        // Force redraw
        parent.getParent().setRedraw(true);

        // Update initial status
        updateStatus();

        // Start update thread
        startUpdateThread();

        return container;
    }

    private void createStatusImages(Display display)
    {
        // Create green circle image (running) with transparent background
        greenImage = StatusImages.createCircleImage(display, 50, 205, 50, 34, 139, 34); // Lime green with dark green border

        // Create grey circle image (stopped) with transparent background
        greyImage = StatusImages.createCircleImage(display, 128, 128, 128, 64, 64, 64); // Grey with dark grey border

        // Create yellow circle image (executing tool) with transparent background
        yellowImage = StatusImages.createCircleImage(display, 255, 215, 0, 184, 134, 11); // Gold with dark goldenrod border
    }

    @Override
    public boolean isDynamic()
    {
        return true;
    }

    private void startUpdateThread()
    {
        updateThread = new Thread(() -> {
            while (!disposed && !Thread.currentThread().isInterrupted())
            {
                try
                {
                    Thread.sleep(STATUS_UPDATE_INTERVAL_MS);
                    Display display = Display.getDefault();
                    if (display != null && !display.isDisposed())
                    {
                        display.asyncExec(this::updateStatus);
                    }
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }, "MCP-Status-Update"); //$NON-NLS-1$
        updateThread.setDaemon(true);
        updateThread.start();
    }

    private void updateStatus()
    {
        if (disposed || container == null || container.isDisposed())
        {
            return;
        }

        ServerRuntime server = ServerAccess.current();

        TransportStatus transports = TransportStatus.read();
        boolean running = transports.running();
        long requestCount = server != null ? server.getRequestCount() : 0;
        int port = server != null ? server.getPort() : 0;
        String currentTool = server != null ? server.getCurrentToolName() : null;
        boolean isExecuting = currentTool != null;
        long executionSeconds = server != null ? server.getToolExecutionSeconds() : 0;

        // Toggle blink state for animation effect
        blinkState = !blinkState;

        updateCircleImage(isExecuting, running);
        labels.updateStatusLabel(isExecuting, currentTool);
        labels.updateCounterLabel(isExecuting, executionSeconds, requestCount);

        String tooltip = labels.buildTooltip(isExecuting, transports, currentTool, port, requestCount);
        refreshCanvas(tooltip);

    }

    private void refreshCanvas(String tooltip)
    {
        if (statusCanvas != null && !statusCanvas.isDisposed())
        {
            statusCanvas.setToolTipText(tooltip);
        }
            // One canvas: repaint it instead of re-laying out labels.
        if (statusCanvas != null && !statusCanvas.isDisposed())
        {
            statusCanvas.redraw();
        }
    }

    /**
     * Updates the circle indicator image: yellow blinking when executing, green
     * when running, grey when stopped.
     */
    private void updateCircleImage(boolean isExecuting, boolean running)
    {
        if (isExecuting)
        {
            // Blink between yellow and green during execution
            currentImage = blinkState ? yellowImage : greenImage;
        }
        else
        {
            currentImage = running ? greenImage : greyImage;
        }
    }

    @Override
    public void dispose()
    {
        disposed = true;

        if (updateThread != null)
        {
            updateThread.interrupt();
        }

        if (font != null && !font.isDisposed())
        {
            font.dispose();
        }

        StatusImages.dispose(greenImage);
        StatusImages.dispose(greyImage);
        StatusImages.dispose(yellowImage);
        menu.dispose();

        super.dispose();
    }
}
