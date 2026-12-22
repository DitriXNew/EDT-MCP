// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.form;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongPredicate;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;

import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormGroup;
import com._1c.g5.v8.dt.form.model.FormItem;
import com._1c.g5.v8.dt.form.model.ManagedFormGroupType;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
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
    static final Bounds IMAGE = new Bounds(2048, 8192, 40_000_000);

    /** The size of the first viewport and the bounds of one image. */
    record Bounds(int initialSide, int maxSide, long maxPixels)
    {
        boolean fit(long width, long height)
        {
            return width <= maxSide && height <= maxSide && width * height <= maxPixels;
        }

        /** The next viewport to try: twice the size in every needed direction, or what the bounds leave of it. */
        Point larger(int width, int height, boolean wider, boolean taller)
        {
            int nextWidth = wider ? Math.min(width * 2, maxSide) : width;
            int nextHeight = taller ? Math.min(height * 2, maxSide) : height;
            if (!fit(nextWidth, nextHeight))
            {
                if (nextWidth > width && nextHeight > height)
                {
                    nextWidth = Math.max(width, (int)Math.sqrt(maxPixels));
                    nextHeight = (int)(maxPixels / nextWidth);
                }
                else if (nextWidth > width)
                {
                    nextWidth = (int)(maxPixels / height);
                }
                else
                {
                    nextHeight = (int)(maxPixels / width);
                }
            }
            return new Point(nextWidth, nextHeight);
        }
    }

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
    private final Bounds bounds;
    private int width;
    private int height;

    FormPreviewCapture(FormPreview preview, LongSupplier nanoClock, LongPredicate pause)
    {
        this(preview, nanoClock, pause, IMAGE);
    }

    FormPreviewCapture(FormPreview preview, LongSupplier nanoClock, LongPredicate pause, Bounds bounds)
    {
        this.bounds = bounds;
        this.width = bounds.initialSide();
        this.height = bounds.initialSide();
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
        BoundedJob.Deadline deadline = deadline(RENDER_MS);
        while (!preview.rendered())
        {
            if (!deadline.admit())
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
        RenderedFrame first = settle(ANY, FRAME_MS);
        if (first == null)
        {
            throw Refusals.state("The form preview stayed blank or did not answer, so no screenshot was taken. Check that the form " //$NON-NLS-1$
                + "has visible elements, the form editor shows them and the EDT log has no error of the form preview, then retry."); //$NON-NLS-1$
        }
        RenderedFrame clean = preview.hasSelection() ? withoutOutline(first) : first;
        if (target == null)
        {
            return clean;
        }
        pages.switching(clean);
        select(target.item());
        RenderedFrame outlined = settle(changedFrom(clean), SELECTION_MS);
        if (outlined == null)
        {
            throw Refusals.state("EDT's form preview does not draw element '" + target.name() //$NON-NLS-1$
                + "', so it cannot be brought into view: it may be invisible or sit in a closed menu. " //$NON-NLS-1$
                + "Check it with get_metadata_details, or capture without showElement."); //$NON-NLS-1$
        }
        select(null);
        RenderedFrame shown = settle(changedFrom(outlined), SELECTION_MS);
        if (shown == null)
        {
            throw Refusals.state("EDT kept the selection outline of element '" + target.name() //$NON-NLS-1$
                + "' in the form preview, so no screenshot was taken. Retry the call."); //$NON-NLS-1$
        }
        pages.shown(shown);
        return shown;
    }

    /** The form after the selection was cleared: the frame must prove that the preview has done it. */
    private RenderedFrame withoutOutline(RenderedFrame first) throws Exception // NOSONAR reflective boundary
    {
        select(null);
        RenderedFrame cleared = settle(changedFrom(first), OUTLINE_MS);
        if (cleared == null && preview.selectsAtOnce())
        {
            cleared = settle(ANY, OUTLINE_MS);
        }
        else if (cleared == null)
        {
            // Either the selected item is not drawn or the preview is late. The outline of the form tells them apart.
            submit(preview::selectForm);
            if (settle(RenderedFrame::isOutlined, SELECTION_MS) != null)
            {
                select(null);
                cleared = settle(frame -> !frame.isOutlined(), SELECTION_MS);
            }
        }
        if (cleared == null)
        {
            throw Refusals.state("The form preview did not show the form without its selection outline, so no " //$NON-NLS-1$
                + "screenshot was taken. Check that the form has visible elements, then retry with refresh=true."); //$NON-NLS-1$
        }
        return cleared;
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
                awaitRender(false);
                if (settle(ANY, FRAME_MS) == null)
                {
                    throw Refusals.state("the new preview shows no form"); //$NON-NLS-1$
                }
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
            // Last: only the window in its own place scrolls to the selection as the editor had it.
            preview.restoreSelection();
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
                RenderedFrame outlined = settle(changedFrom(last), OUTLINE_MS);
                last = outlined != null ? outlined : last;
            }
            select(null);
            return before.sameAs(settle(changedFrom(last), OUTLINE_MS));
        }
    }

    private interface Selection
    {
        boolean submit() throws Exception; // NOSONAR reflective boundary
    }

    private void select(FormItem item) throws Exception // NOSONAR reflective boundary
    {
        submit(() -> preview.select(item));
    }

    private void submit(Selection selection) throws Exception // NOSONAR reflective boundary
    {
        BoundedJob.Deadline deadline = deadline(SELECTION_MS);
        while (!selection.submit())
        {
            if (!deadline.admit())
            {
                throw Refusals.state("EDT's form preview does not accept a selection, so no screenshot was taken. " //$NON-NLS-1$
                    + "Retry with refresh=true."); //$NON-NLS-1$
            }
            pause();
        }
    }

    private static final Predicate<RenderedFrame> ANY = form -> true;

    private static Predicate<RenderedFrame> changedFrom(RenderedFrame previous)
    {
        return form -> !form.sameAs(previous);
    }

    /** The painted form once two consecutive frames are equal and it is the wanted one; {@code null} at the bound. */
    private RenderedFrame settle(Predicate<RenderedFrame> wanted, long bound) throws Exception // NOSONAR reflective boundary
    {
        BoundedJob.Deadline deadline = deadline(bound);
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
                    deadline = deadline(bound);
                    frame = null;
                }
                else
                {
                    RenderedFrame form = frame.crop(area);
                    // A border around one flat colour is a form whose content is not painted yet.
                    if (!form.isBlank() && wanted.test(form))
                    {
                        return form;
                    }
                }
            }
            last = frame;
            if (!deadline.admit())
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
        Point next = bounds.larger(width, height, !wide || tall, !tall || wide);
        if (next.x <= width && next.y <= height)
        {
            throw tooLarge(width, height);
        }
        width = next.x;
        height = next.y;
        preview.resize(width, height);
    }

    /** Refuses a preview of a known size that is over the bound of one image. */
    static void requireFits(long width, long height)
    {
        if (!IMAGE.fit(width, height))
        {
            long most = Math.max(1, Math.min(width, IMAGE.maxSide()));
            throw tooLarge(most, Math.min(height, Math.min(IMAGE.maxSide(), IMAGE.maxPixels() / most)));
        }
    }

    private static RuntimeException tooLarge(long width, long height)
    {
        return Refusals.state("The form preview does not fit " + width + "x" + height //$NON-NLS-1$ //$NON-NLS-2$
            + " pixels, and a cut image is not returned. Choose a smaller resolution or scale in the form editor, " //$NON-NLS-1$
            + "or read the form with get_metadata_details."); //$NON-NLS-1$
    }

    private BoundedJob.Deadline deadline(long millis)
    {
        return new BoundedJob.Deadline(millis, nanoClock);
    }

    private void pause()
    {
        if (!pause.test(POLL_MS))
        {
            throw Refusals.state("The screenshot was cancelled."); //$NON-NLS-1$
        }
    }
}
