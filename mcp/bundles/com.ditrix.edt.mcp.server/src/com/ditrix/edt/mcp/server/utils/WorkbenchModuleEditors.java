// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.emf.common.util.URI;
import org.eclipse.jface.text.IDocument;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.texteditor.ITextEditor;
import org.eclipse.xtext.ui.editor.XtextEditor;

/**
 * The BSL module editors the workbench marks as changed, with the text each one holds now. Xtext's dirty-state manager
 * keeps one editor per module and drops the module when that editor closes, even while a clone of it on the same
 * document still holds the unsaved text; the workbench marks every such editor.
 */
public final class WorkbenchModuleEditors
{
    /** A busy UI may not hold a Git command or a write for long; the caller then refuses as unverified. */
    static final long GUARD_WAIT_MILLIS = 5_000;

    /** A read only adds a note, so it waits less and answers without the note. */
    static final long NOTE_WAIT_MILLIS = 1_000;

    /** What a test put in place of the workbench, {@code null} for the workbench itself. */
    private static volatile Function<Set<String>, List<Buffer>> replaced;

    private WorkbenchModuleEditors()
    {
    }

    /**
     * The buffers of the changed BSL module editors of {@code projects}, one per editor, so two editors of one module
     * are both there. Editors of other projects are not read. Throws when the workbench cannot answer within the wait,
     * so that no caller takes that for clean. The wait is for the UI thread, which may itself wait for a workspace rule
     * or a BM transaction: call it holding neither.
     */
    static List<Buffer> changed(Set<String> projects, long waitMillis)
    {
        Function<Set<String>, List<Buffer>> editors = replaced;
        return editors != null ? editors.apply(projects)
            : fromWorkbench(projects, BoundedUiCall.workbenchExecutorOrNull(), waitMillis, PlatformUI::getWorkbench);
    }

    /** Whether there is a workbench to ask. Before it starts and after it closes no editor is open. */
    static boolean running()
    {
        return replaced != null || PlatformUI.isWorkbenchRunning();
    }

    /** Test seam: what {@link #changed} answers; {@code null} restores the workbench. */
    public static void replaceForTest(Function<Set<String>, List<Buffer>> editors)
    {
        replaced = editors;
    }

    /**
     * Seam: {@code executor} stands for the workbench display ({@code null} for none); {@code workbench} is asked for
     * on the UI thread.
     */
    static List<Buffer> fromWorkbench(Set<String> projects, BoundedUiCall.UiExecutor executor, long timeoutMillis,
        Supplier<IWorkbench> workbench)
    {
        List<Buffer> buffers = new ArrayList<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Runnable work = () -> {
            try
            {
                collect(projects, workbench.get(), buffers);
            }
            catch (RuntimeException | LinkageError e)
            {
                failure.set(e);
            }
        };
        BoundedUiCall.Dispatch dispatch = BoundedUiCall.dispatch(executor, work, timeoutMillis,
            BoundedUiCall.UiThreadPolicy.RUN_INLINE);
        if (dispatch.outcome() != BoundedUiCall.Outcome.COMPLETED || failure.get() != null)
        {
            throw new IllegalStateException("The workbench did not list its changed editors: " + dispatch.outcome()); //$NON-NLS-1$
        }
        return buffers;
    }

    private static void collect(Set<String> projects, IWorkbench workbench, List<Buffer> buffers)
    {
        for (IWorkbenchWindow window : workbench.getWorkbenchWindows())
        {
            for (IWorkbenchPage page : window.getPages())
            {
                for (IEditorPart part : page.getDirtyEditors())
                {
                    for (ITextEditor editor : textEditors(part))
                    {
                        IFile file = editor.getEditorInput() == null ? null
                            : editor.getEditorInput().getAdapter(IFile.class);
                        if (file == null || !"bsl".equals(file.getFileExtension()) //$NON-NLS-1$
                            || !projects.contains(file.getProject().getName()))
                        {
                            continue;
                        }
                        IDocument document = editor.getDocumentProvider() == null ? null
                            : editor.getDocumentProvider().getDocument(editor.getEditorInput());
                        buffers.add(new Buffer(URI.createPlatformResourceURI(file.getFullPath().toString(), true),
                            document == null ? null : document.get()));
                    }
                }
            }
        }
    }

    /**
     * The part itself when it is a text editor, and the module editor it embeds, found as the other tools find it:
     * a container that is a text editor of its own may still embed one.
     */
    private static List<ITextEditor> textEditors(IEditorPart part)
    {
        List<ITextEditor> editors = new ArrayList<>(3);
        for (ITextEditor editor : new ITextEditor[] { part instanceof ITextEditor text ? text : null,
            part.getAdapter(XtextEditor.class), part.getAdapter(ITextEditor.class) })
        {
            if (editor != null && editors.stream().noneMatch(known -> known == editor))
            {
                editors.add(editor);
            }
        }
        return editors;
    }

    /** One changed editor's buffer: its module and the text it holds now, {@code null} when it has no document. */
    public record Buffer(URI uri, String text)
    {
    }
}
