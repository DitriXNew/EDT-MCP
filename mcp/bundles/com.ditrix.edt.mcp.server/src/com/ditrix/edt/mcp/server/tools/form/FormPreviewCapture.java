// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.form;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.LongPredicate;
import java.util.function.LongSupplier;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.swt.graphics.Rectangle;

import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormGroup;
import com._1c.g5.v8.dt.form.model.FormItem;
import com._1c.g5.v8.dt.form.model.ManagedFormGroupType;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.Refusals;

/**
 * Reads one complete, painted image from a {@link FormPreview} and puts the editor back. The renderer
 * sends no "painted" signal, so two equal consecutive frames mean done.
 */
final class FormPreviewCapture
{
    static final long RENDER_MS = 60_000;
    static final long FRAME_MS = 10_000;
    static final long SELECTION_MS = 4_000;
    /** An outline the preview does not draw (a hidden item) must not cost the whole selection wait. */
    static final long OUTLINE_MS = 1_000;
    static final long POLL_MS = 60;
    static final int INITIAL_SIDE = 2048;
    static final int MAX_SIDE = 8192;
    static final long MAX_PIXELS = 40_000_000;

    /** The element to show, and the items whose selection brings the default pages and the top of the form back. */
    record Target(String name, FormItem item, List<FormItem> defaults)
    {
        static Target of(String name, FormItem item)
        {
            List<FormItem> defaults = new ArrayList<>();
            EObject container = item.eContainer();
            for (; container != null && !(container instanceof Form); container = container.eContainer())
            {
                if (container instanceof FormGroup group && group.getType() == ManagedFormGroupType.PAGES)
                {
                    group.getItems().stream().filter(FormGroup.class::isInstance).findFirst().ifPresent(defaults::add);
                }
            }
            if (container instanceof Form form && !form.getItems().isEmpty())
            {
                defaults.add(form.getItems().get(0));
            }
            return new Target(name, item, List.copyOf(defaults));
        }
    }

    private final FormPreview preview;
    private final LongSupplier nanoClock;
    private final LongPredicate pause;
    private int width = INITIAL_SIDE;
    private int height = INITIAL_SIDE;

    FormPreviewCapture(FormPreview preview, LongSupplier nanoClock, LongPredicate pause)
    {
        this.preview = preview;
        this.nanoClock = nanoClock;
        this.pause = pause;
    }

    RenderedFrame capture(Target target, boolean refresh) throws Exception // NOSONAR reflective boundary
    {
        if (refresh)
        {
            preview.refresh();
        }
        awaitRender(refresh);
        Pages pages = new Pages(target);
        RenderedFrame image = null;
        Exception failure = null;
        try
        {
            image = read(target, pages);
        }
        catch (Exception e) // NOSONAR the editor is put back whatever the read failed with
        {
            failure = e;
        }
        String left = putBack(pages);
        if (failure != null)
        {
            throw left == null ? failure : Refusals.state(failure.getMessage() + ' ' + left);
        }
        if (left != null)
        {
            throw Refusals.state(left);
        }
        return image;
    }

    private void awaitRender(boolean refresh) throws Exception // NOSONAR reflective boundary
    {
        long end = deadline(RENDER_MS);
        while (!preview.rendered())
        {
            if (expired(end))
            {
                throw Refusals.state((refresh
                    ? "refresh=true was requested but the form could not be re-rendered in time, so no stale image is returned. " //$NON-NLS-1$
                    : "EDT has not rendered the form in time, so there is no image to return. ") //$NON-NLS-1$
                    + "Check the EDT log for errors of the form preview, then retry."); //$NON-NLS-1$
            }
            pause();
        }
    }

    private RenderedFrame read(Target target, Pages pages) throws Exception // NOSONAR reflective boundary
    {
        preview.resize(width, height);
        RenderedFrame first = settle(null, FRAME_MS);
        if (first == null)
        {
            throw Refusals.state("The form preview stayed blank, so no screenshot was taken. Check that the form " //$NON-NLS-1$
                + "has visible elements, the form editor shows them and the EDT log has no error of the form preview, then retry."); //$NON-NLS-1$
        }
        RenderedFrame clean = first;
        if (preview.hasSelection())
        {
            select(null);
            RenderedFrame cleared = settle(first, OUTLINE_MS);
            clean = cleared != null ? cleared : first;
        }
        if (target == null)
        {
            return clean;
        }
        pages.switching(clean);
        select(target.item());
        RenderedFrame outlined = settle(clean, SELECTION_MS);
        if (outlined == null)
        {
            throw Refusals.state("EDT's form preview does not draw element '" + target.name() //$NON-NLS-1$
                + "', so it cannot be brought into view: it may be invisible or sit in a closed menu. " //$NON-NLS-1$
                + "Check it with get_metadata_details, or capture without showElement."); //$NON-NLS-1$
        }
        select(null);
        RenderedFrame shown = settle(outlined, SELECTION_MS);
        if (shown == null)
        {
            throw Refusals.state("EDT kept the selection outline of element '" + target.name() //$NON-NLS-1$
                + "' in the form preview, so no screenshot was taken. Retry the call."); //$NON-NLS-1$
        }
        pages.shown(shown);
        return shown;
    }

    /** Restores the pages, the selection and the place of the preview. Returns what could not be restored. */
    private String putBack(Pages pages)
    {
        String left = null;
        try
        {
            if (!pages.back())
            {
                preview.startOver();
            }
            else
            {
                preview.restoreSelection();
            }
        }
        catch (Exception e) // NOSONAR reported to the caller
        {
            Log.warning("Could not restore the form preview after a screenshot: " + e); //$NON-NLS-1$
            left = "The form editor could not be returned to the page it showed before: close and reopen it."; //$NON-NLS-1$
        }
        try
        {
            preview.release();
        }
        catch (Exception e) // NOSONAR reported to the caller
        {
            Log.warning("Could not return the form preview to its editor: " + e); //$NON-NLS-1$
            left = "The form preview could not be returned to its editor: close and reopen the form editor."; //$NON-NLS-1$
        }
        return left;
    }

    /** What the pages showed before and after {@code showElement}. */
    private final class Pages
    {
        private final Target target;
        private RenderedFrame before;
        private RenderedFrame after;

        Pages(Target target)
        {
            this.target = target;
        }

        void switching(RenderedFrame clean)
        {
            before = clean;
        }

        void shown(RenderedFrame frame)
        {
            after = frame;
        }

        /** Selects the default pages; the image proves whether the editor shows what it showed before. */
        boolean back() throws Exception // NOSONAR reflective boundary
        {
            if (before == null || before.sameAs(after))
            {
                return true;
            }
            if (after == null || Thread.currentThread().isInterrupted())
            {
                return false;
            }
            RenderedFrame last = after;
            for (FormItem item : target.defaults())
            {
                select(item);
                RenderedFrame outlined = settle(last, OUTLINE_MS);
                last = outlined != null ? outlined : last;
            }
            select(null);
            return before.sameAs(settle(last, OUTLINE_MS));
        }
    }

    private void select(FormItem item) throws Exception // NOSONAR reflective boundary
    {
        long end = deadline(SELECTION_MS);
        while (!preview.select(item))
        {
            if (expired(end))
            {
                throw Refusals.state("EDT's form preview does not accept a selection, so no screenshot was taken. " //$NON-NLS-1$
                    + "Retry with refresh=true."); //$NON-NLS-1$
            }
            pause();
        }
    }

    /** The form once two consecutive frames are equal and differ from {@code previous}; {@code null} at the bound. */
    private RenderedFrame settle(RenderedFrame previous, long bound) throws Exception // NOSONAR reflective boundary
    {
        long end = deadline(bound);
        RenderedFrame last = null;
        while (true)
        {
            RenderedFrame frame = preview.frame();
            if (frame != null && frame.isBlank())
            {
                frame = null;
            }
            if (frame != null && frame.sameAs(last))
            {
                Rectangle area = preview.formArea(frame);
                if (area == null)
                {
                    grow(frame);
                    end = deadline(bound);
                    frame = null;
                }
                else
                {
                    RenderedFrame form = frame.crop(area);
                    // A border around one flat colour is a form whose content is not painted yet.
                    if (!form.isBlank() && !form.sameAs(previous))
                    {
                        return form;
                    }
                }
            }
            last = frame;
            if (expired(end))
            {
                return null;
            }
            pause();
        }
    }

    private void grow(RenderedFrame frame)
    {
        boolean wide = frame.showsRightEdge();
        boolean tall = frame.showsBottomEdge();
        int nextWidth = wide && !tall ? width : width * 2;
        int nextHeight = tall && !wide ? height : height * 2;
        if (nextWidth > MAX_SIDE || nextHeight > MAX_SIDE || (long)nextWidth * nextHeight > MAX_PIXELS)
        {
            throw Refusals.state("The form preview does not fit " + width + "x" + height //$NON-NLS-1$ //$NON-NLS-2$
                + " pixels, and a cut image is not returned. Choose a smaller resolution or scale in the form editor, " //$NON-NLS-1$
                + "or read the form with get_metadata_details."); //$NON-NLS-1$
        }
        width = nextWidth;
        height = nextHeight;
        preview.resize(width, height);
    }

    private long deadline(long millis)
    {
        return nanoClock.getAsLong() + TimeUnit.MILLISECONDS.toNanos(millis);
    }

    private boolean expired(long end)
    {
        return nanoClock.getAsLong() - end >= 0;
    }

    private void pause()
    {
        if (!pause.test(POLL_MS))
        {
            throw Refusals.state("The screenshot was cancelled."); //$NON-NLS-1$
        }
    }
}
