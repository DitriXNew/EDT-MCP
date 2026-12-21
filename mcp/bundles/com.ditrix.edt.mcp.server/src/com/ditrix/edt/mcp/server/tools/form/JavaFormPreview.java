// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.form;

import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.jface.viewers.Viewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.PaletteData;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Event;

import com._1c.g5.v8.dt.form.model.FormItem;
import com.ditrix.edt.mcp.server.utils.ReflectionUtils;

/**
 * The Java preview: one SWT control that paints the form itself. Its paint listener draws into an image,
 * because {@code Control.print} returns a blank one for this control.
 */
final class JavaFormPreview implements FormPreview
{
    private final Viewer viewer;
    private final Object representation;
    private final Object view;
    private final ISelection selection;
    private Object baselineSession;

    /** Created on the UI thread: clearing the outline also clears the selection the view reports. */
    JavaFormPreview(Viewer viewer, Object representation, Object view)
    {
        this.viewer = viewer;
        this.representation = representation;
        this.view = view;
        this.selection = viewer.getSelection();
    }

    @Override
    public void refresh() throws Exception
    {
        baselineSession = session();
        EdtUi.run(viewer::refresh);
    }

    @Override
    public boolean rendered() throws Exception
    {
        Object session = session();
        return session != null && session != baselineSession;
    }

    private Object session() throws Exception
    {
        return ReflectionUtils.getFieldValue(representation, "hippoSession"); //$NON-NLS-1$
    }

    @Override
    public void resize(int width, int height)
    {
        // The control already has the size of the whole form.
    }

    @Override
    public RenderedFrame frame() throws Exception
    {
        return rendered() ? EdtUi.call(this::paint) : null;
    }

    private RenderedFrame paint() throws Exception
    {
        Control control = (Control)ReflectionUtils.invokeMethod(view, "getControl"); //$NON-NLS-1$
        if (control == null || control.isDisposed())
        {
            return null;
        }
        Point size = control.getSize();
        if (size.x <= 0 || size.y <= 0)
        {
            return null;
        }
        // An image without an alpha channel: the text of the form is lost in one that has it.
        Image image = new Image(control.getDisplay(),
            new ImageData(size.x, size.y, 24, new PaletteData(0xFF, 0xFF00, 0xFF0000)));
        GC gc = new GC(image);
        try
        {
            gc.setBackground(control.getBackground());
            gc.fillRectangle(0, 0, size.x, size.y);
            Event paint = new Event();
            paint.gc = gc;
            paint.width = size.x;
            paint.height = size.y;
            control.notifyListeners(SWT.Paint, paint);
            return RenderedFrame.of(image.getImageData());
        }
        finally
        {
            gc.dispose();
            image.dispose();
        }
    }

    @Override
    public Rectangle formArea(RenderedFrame frame)
    {
        return new Rectangle(0, 0, frame.width(), frame.height());
    }

    @Override
    public boolean hasSelection()
    {
        return !selection.isEmpty();
    }

    @Override
    public boolean select(FormItem item) throws Exception
    {
        EdtUi.run(() -> viewer.setSelection(item == null ? StructuredSelection.EMPTY : new StructuredSelection(item), true));
        return true;
    }

    @Override
    public boolean selectForm() throws Exception
    {
        Object form = ReflectionUtils.getFieldValue(representation, "form"); //$NON-NLS-1$
        EdtUi.run(() -> viewer.setSelection(new StructuredSelection(form), true));
        return true;
    }

    /** The control paints on the caller's request, so a frame is never older than the selection. */
    @Override
    public boolean selectsAtOnce()
    {
        return true;
    }

    @Override
    public void restoreSelection() throws Exception
    {
        EdtUi.run(() -> viewer.setSelection(selection, true));
    }

    @Override
    public void startOver() throws Exception
    {
        restoreSelection();
        refresh();
    }

    @Override
    public void release()
    {
        // Nothing was moved.
    }
}
