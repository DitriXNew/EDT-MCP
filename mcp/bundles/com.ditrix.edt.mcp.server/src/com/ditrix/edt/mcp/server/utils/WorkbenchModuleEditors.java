// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.emf.common.util.URI;
import org.eclipse.jface.text.IDocument;
import org.eclipse.ui.IEditorPart;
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
    /** A busy UI may not hold a Git command for long; the guard then refuses as unverified. */
    private static final long UI_TIMEOUT_MILLIS = 5_000;

    private static final Function<Set<String>, Map<URI, String>> WORKBENCH = WorkbenchModuleEditors::fromWorkbench;

    private static volatile Function<Set<String>, Map<URI, String>> source = WORKBENCH;

    private WorkbenchModuleEditors()
    {
    }

    /**
     * Platform URIs of the changed BSL module editors of {@code projects}, each with its document's text ({@code null}
     * when the editor has no document). Editors of other projects are not read. Throws when the workbench cannot answer
     * within the wait, so that no caller takes that for clean.
     */
    static Map<URI, String> changed(Set<String> projects)
    {
        return source.apply(projects);
    }

    /** Test seam: what {@link #changed} answers; {@code null} restores the workbench. */
    public static void replaceForTest(Function<Set<String>, Map<URI, String>> editors)
    {
        source = editors == null ? WORKBENCH : editors;
    }

    private static Map<URI, String> fromWorkbench(Set<String> projects)
    {
        return fromWorkbench(projects, BoundedUiCall.workbenchExecutorOrNull(), UI_TIMEOUT_MILLIS,
            WorkbenchModuleEditors::dirtyEditorParts);
    }

    /**
     * Seam: {@code executor} stands for the workbench display ({@code null} for none); {@code dirtyParts} lists the
     * changed editor parts and is called on the UI thread.
     */
    static Map<URI, String> fromWorkbench(Set<String> projects, BoundedUiCall.UiExecutor executor, long timeoutMillis,
        Supplier<List<IEditorPart>> dirtyParts)
    {
        Map<URI, String> editors = new LinkedHashMap<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Runnable work = () -> {
            try
            {
                collect(projects, dirtyParts.get(), editors);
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
        return editors;
    }

    private static List<IEditorPart> dirtyEditorParts()
    {
        List<IEditorPart> parts = new ArrayList<>();
        for (IWorkbenchWindow window : PlatformUI.getWorkbench().getWorkbenchWindows())
        {
            for (IWorkbenchPage page : window.getPages())
            {
                parts.addAll(Arrays.asList(page.getDirtyEditors()));
            }
        }
        return parts;
    }

    /** The module editor itself, or the one an editor embeds (as the other tools find it); {@code null} for none. */
    private static ITextEditor textEditor(IEditorPart part)
    {
        if (part instanceof ITextEditor text)
        {
            return text;
        }
        XtextEditor xtext = part.getAdapter(XtextEditor.class);
        return xtext != null ? xtext : part.getAdapter(ITextEditor.class);
    }

    private static void collect(Set<String> projects, List<IEditorPart> parts, Map<URI, String> editors)
    {
        for (IEditorPart part : parts)
        {
            ITextEditor editor = textEditor(part);
            IFile file = editor == null || editor.getEditorInput() == null ? null
                : editor.getEditorInput().getAdapter(IFile.class);
            if (file == null || !"bsl".equals(file.getFileExtension()) //$NON-NLS-1$
                || !projects.contains(file.getProject().getName()))
            {
                continue;
            }
            IDocument document = editor.getDocumentProvider() == null ? null
                : editor.getDocumentProvider().getDocument(editor.getEditorInput());
            editors.putIfAbsent(URI.createPlatformResourceURI(file.getFullPath().toString(), true),
                document == null ? null : document.get());
        }
    }
}
