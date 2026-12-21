// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.form;

import java.util.concurrent.locks.ReentrantLock;

import org.eclipse.core.runtime.Platform;
import org.eclipse.jface.viewers.Viewer;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.EditorScreenshotHelper;
import com.ditrix.edt.mcp.server.utils.EditorScreenshotHelper.CaptureResult;
import com.ditrix.edt.mcp.server.utils.FormEditorAddress;
import com.ditrix.edt.mcp.server.utils.InterruptiblePause;
import com.ditrix.edt.mcp.server.utils.ReflectionUtils;
import com.ditrix.edt.mcp.server.utils.Refusals;

/** The form screenshot of EDT 2027.1 or newer, where the editor exposes no image and its preview is read instead. */
public final class FormPreviewScreenshot
{
    /** The refusal outside Windows. */
    public static final String WINDOWS_ONLY = "EDT 2027.1 gives no form image on this operating system: " //$NON-NLS-1$
        + "get_form_screenshot reads the form preview on Windows only. Use get_metadata_details for the form tree " //$NON-NLS-1$
        + "or get_form_layout_snapshot in Java render mode for bounds."; //$NON-NLS-1$

    /** The separate preview window lays the form out in another size and ignores refresh and selection. */
    static final String SEPARATE_WINDOW = "EDT shows this form in a separate preview window, which does not match " //$NON-NLS-1$
        + "the form editor, so no screenshot was taken. Turn the separate window off in EDT's form rendering " //$NON-NLS-1$
        + "preferences (get_server_status shows it as nativeFormStandaloneWindow), then retry."; //$NON-NLS-1$

    /** One capture at a time: a second one would reopen, resize or reselect the same preview. */
    private static final ReentrantLock CAPTURE = new ReentrantLock(true);

    private record Editor(FormPreview preview, Object representation, FormPreviewCapture.Target target)
    {
    }

    private FormPreviewScreenshot()
    {
    }

    /**
     * Captures the requested form, or the active form editor.
     *
     * @param requested the form resolved through the model, or {@code null} for the active editor
     * @param showElement the element to bring into view, or {@code null}/empty
     * @param refresh whether to render again first
     * @param product what the caller returns, named in the wrong-form errors
     * @return the PNG or the error
     */
    public static CaptureResult capture(FormEditorAddress requested, String showElement, boolean refresh, String product)
    {
        boolean windows = Platform.OS_WIN32.equals(Platform.getOS());
        boolean named = showElement != null && !showElement.isEmpty();
        if (!windows && !named)
        {
            return failed(WINDOWS_ONLY);
        }
        boolean locked = false;
        try
        {
            CAPTURE.lockInterruptibly();
            locked = true;
            Editor editor = EdtUi.call(() -> open(requested, named ? showElement : null, windows, product));
            RenderedFrame image = new FormPreviewCapture(editor.preview(), System::nanoTime, InterruptiblePause::pause)
                .capture(editor.target(), refresh);
            String fqn = requested == null ? null : requested.fqn();
            String otherForm = EdtUi.call(
                () -> EditorScreenshotHelper.representationGuardError(editor.representation(), fqn, product));
            return otherForm != null ? failed(otherForm)
                : CaptureResult.success(EditorScreenshotHelper.encodePng(image.toImageData()));
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return failed("The screenshot was cancelled."); //$NON-NLS-1$
        }
        catch (Exception e) // NOSONAR every failure becomes the tool's error
        {
            if (e instanceof Refusals.Marker)
            {
                return failed(e.getMessage());
            }
            Log.error("Failed to capture form screenshot", e); //$NON-NLS-1$
            return failed("Failed to capture form screenshot: " + e.getMessage()); //$NON-NLS-1$
        }
        finally
        {
            if (locked)
            {
                CAPTURE.unlock();
            }
        }
    }

    private static Editor open(FormEditorAddress requested, String showElement, boolean windows, String product)
        throws Exception // NOSONAR reflective boundary
    {
        EditorScreenshotHelper.FormEditorTarget editor = EditorScreenshotHelper.resolveFormEditor(requested, product);
        if (editor.getError() != null)
        {
            throw Refusals.state(editor.getError());
        }
        // An unknown name is refused before anything is rendered, on every system.
        FormPreviewCapture.Target target = null;
        if (showElement != null)
        {
            EditorScreenshotHelper.ShowElementTarget found =
                EditorScreenshotHelper.resolveShowElement(editor.getRepresentation(), showElement);
            if (found.getError() != null)
            {
                throw Refusals.state(found.getError());
            }
            target = FormPreviewCapture.Target.of(showElement, found.getItem());
        }
        if (!windows)
        {
            throw Refusals.state(WINDOWS_ONLY);
        }
        Viewer viewer = (Viewer)editor.getViewer();
        boolean nativeRender = (Boolean)ReflectionUtils.invokeMethod(viewer, "isNativeWindow"); //$NON-NLS-1$
        if (nativeRender && (Boolean)ReflectionUtils.invokeMethod(viewer, "isStandaloneWindow")) //$NON-NLS-1$
        {
            throw Refusals.state(SEPARATE_WINDOW);
        }
        Object representation = editor.getRepresentation();
        Object view = ReflectionUtils.getFieldValue(representation, "view"); //$NON-NLS-1$
        FormPreview preview = nativeRender
            ? new NativeFormPreview(viewer, view) : new JavaFormPreview(viewer, representation, view);
        return new Editor(preview, representation, target);
    }

    private static CaptureResult failed(String message)
    {
        return CaptureResult.error(ToolResult.error(message).toJson());
    }
}
