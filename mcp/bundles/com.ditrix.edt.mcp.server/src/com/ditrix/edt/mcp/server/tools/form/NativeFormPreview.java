// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.form;

import java.lang.reflect.Method;
import java.util.Map;

import org.eclipse.jface.viewers.Viewer;
import org.eclipse.swt.graphics.Rectangle;

import com._1c.g5.v8.dt.form.model.FormItem;
import com.ditrix.edt.mcp.server.utils.ReflectionUtils;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.clientwindow.RenderWindow;

/**
 * The native preview: a render process per editor draws the form in its own window. The editor's render
 * service names that process and places the window, so the pixels can only be this editor's form.
 */
final class NativeFormPreview implements FormPreview
{
    private static final String WINDOW_CLASS = "V8Window"; //$NON-NLS-1$
    /** Left of every monitor, still within the 16-bit window coordinates. */
    private static final int OFFSCREEN_X = -30_000;
    private static final int OFFSCREEN_Y = 100;
    private static final long[] NOTHING = {};
    /** EDT's id of the form itself in a selection. */
    private static final long[] FORM = { 0 };

    private final Viewer viewer;
    private final Object view;
    private Object baselineLoader;
    private long baselineRender;
    private Rectangle wanted;

    NativeFormPreview(Viewer viewer, Object view)
    {
        this.viewer = viewer;
        this.view = view;
    }

    @Override
    public void refresh() throws Exception
    {
        Object loader = loader();
        baselineLoader = loader;
        baselineRender = loader == null ? 0 : (Long)member(member(loader, "renderState"), "sequence"); //$NON-NLS-1$ //$NON-NLS-2$
        EdtUi.run(viewer::refresh);
    }

    @Override
    public boolean rendered() throws Exception
    {
        Object service = service();
        if (service == null)
        {
            return false;
        }
        if ((Boolean)call(service, "hasRenderingFailure")) //$NON-NLS-1$
        {
            throw Refusals.state("EDT's form renderer reported an error, so there is no form image. " //$NON-NLS-1$
                + "The form editor shows the error text instead of the form; the EDT log has it too."); //$NON-NLS-1$
        }
        Object loader = loader();
        if (loader == null)
        {
            return false;
        }
        Object state = member(loader, "renderState"); //$NON-NLS-1$
        long render = (Long)member(state, "sequence"); //$NON-NLS-1$
        return render > (loader == baselineLoader ? baselineRender : 0) && !(Boolean)member(state, "pending"); //$NON-NLS-1$
    }

    @Override
    public void resize(int width, int height)
    {
        wanted = new Rectangle(OFFSCREEN_X, OFFSCREEN_Y, width, height);
    }

    @Override
    public RenderedFrame frame() throws Exception
    {
        if (!rendered())
        {
            return null;
        }
        // The editor places the window again after its own events, so ask on every read; EDT drops repeats.
        Object service = service();
        ReflectionUtils.invoke(method(service, "windowUpdate", long.class, long.class, int.class, int.class, //$NON-NLS-1$
            int.class, int.class, boolean.class), service, formId(), member(service, "nativeOwnerHandle"), //$NON-NLS-1$
            wanted.x, wanted.y, wanted.width, wanted.height, true);
        RenderWindow window = RenderWindow.visible(processId(), WINDOW_CLASS);
        if (window == null || !wanted.equals(window.bounds()))
        {
            return null;
        }
        RenderWindow.Pixels pixels = window.pixels();
        return pixels == null ? null : new RenderedFrame(pixels.width(), pixels.height(), pixels.rgb());
    }

    @Override
    public Rectangle formArea(RenderedFrame frame)
    {
        return frame.borderedForm();
    }

    @Override
    public boolean hasSelection() throws Exception
    {
        return EdtUi.call(() -> !viewer.getSelection().isEmpty());
    }

    @Override
    public boolean select(FormItem item) throws Exception
    {
        return select(item == null ? NOTHING : new long[] { item.getId() });
    }

    @Override
    public boolean selectForm() throws Exception
    {
        return select(FORM);
    }

    /** The render process gets a selection as a message and does not confirm it. */
    @Override
    public boolean selectsAtOnce()
    {
        return false;
    }

    private boolean select(long[] ids) throws Exception
    {
        Object service = service();
        return service != null && (Boolean)ReflectionUtils.invoke(
            method(service, "selectionUpdate", long.class, long[].class), service, formId(), ids); //$NON-NLS-1$
    }

    @Override
    public void restoreSelection() throws Exception
    {
        EdtUi.run(() -> viewer.setSelection(viewer.getSelection(), true));
    }

    @Override
    public void startOver() throws Exception
    {
        Object service = service();
        if (service != null)
        {
            call(service, "retryNativeRendering"); //$NON-NLS-1$
        }
        EdtUi.run(viewer::refresh);
    }

    @Override
    public void release() throws Exception
    {
        if (wanted == null)
        {
            return;
        }
        Method place = ReflectionUtils.findMethod(view.getClass(), "updateNativeWindowState"); //$NON-NLS-1$
        if (place == null)
        {
            throw missing("updateNativeWindowState"); //$NON-NLS-1$
        }
        place.setAccessible(true); // NOSONAR EDT internals
        EdtUi.call(() -> ReflectionUtils.invoke(place, view));
    }

    /** The render process EDT started for this editor. */
    private long processId() throws Exception
    {
        Object loader = loader();
        if (loader == null)
        {
            throw Refusals.state("The form preview was closed during the capture. Retry the call."); //$NON-NLS-1$
        }
        Object holder = member(member(loader, "processManager"), "processWrappersHolder"); //$NON-NLS-1$ //$NON-NLS-2$
        Object wrapper = ((Map<?, ?>)call(holder, "getProcessWrappers")).get(member(loader, "id")); //$NON-NLS-1$ //$NON-NLS-2$
        Object process = wrapper == null ? null : ReflectionUtils.getFieldValue(wrapper, "process"); //$NON-NLS-1$
        if (!(process instanceof Process started))
        {
            throw Refusals.state("The render process of this form preview has ended. Retry with refresh=true."); //$NON-NLS-1$
        }
        return started.pid();
    }

    private Object service() throws Exception
    {
        return ReflectionUtils.getFieldValue(view, "renderService"); //$NON-NLS-1$
    }

    private Object loader() throws Exception
    {
        Object service = service();
        return service == null ? null : ReflectionUtils.getFieldValue(service, "visualizerLoader"); //$NON-NLS-1$
    }

    private long formId() throws Exception
    {
        return (Long)member(view, "nativeFormId"); //$NON-NLS-1$
    }

    private static Object member(Object owner, String name) throws Exception
    {
        Object value = ReflectionUtils.getFieldValue(owner, name);
        if (value == null)
        {
            throw missing(name);
        }
        return value;
    }

    private static Object call(Object owner, String name) throws Exception
    {
        return ReflectionUtils.invoke(method(owner, name), owner);
    }

    private static Method method(Object owner, String name, Class<?>... parameters)
    {
        Method method = ReflectionUtils.publicMethodOrNull(owner.getClass(), name, parameters);
        if (method == null)
        {
            throw missing(name);
        }
        method.setAccessible(true); // NOSONAR a public method of an EDT class that is not public
        return method;
    }

    private static IllegalStateException missing(String name)
    {
        return new IllegalStateException("this EDT release has no form preview member '" + name + "'"); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
