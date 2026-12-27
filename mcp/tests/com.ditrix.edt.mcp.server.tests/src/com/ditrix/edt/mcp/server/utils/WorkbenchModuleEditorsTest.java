// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.Path;
import org.eclipse.emf.common.util.URI;
import org.eclipse.jface.text.Document;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.texteditor.IDocumentProvider;
import org.eclipse.ui.texteditor.ITextEditor;
import org.eclipse.xtext.ui.editor.XtextEditor;
import org.junit.Test;

/** A workbench that cannot list its changed editors is never taken for one that has none. */
public class WorkbenchModuleEditorsTest
{
    private static final Set<String> GUARDED = Set.of("Base"); //$NON-NLS-1$

    /** No workbench in this test runtime: what the real lookup meets here. */
    private static final Supplier<IWorkbench> NO_WORKBENCH = () -> {
        throw new IllegalStateException("Workbench has not been created yet."); //$NON-NLS-1$
    };

    /** A UI thread of its own: the listing runs there, after the caller has started waiting. */
    private static BoundedUiCall.UiExecutor uiThread()
    {
        return new BoundedUiCall.UiExecutor()
        {
            @Override
            public boolean isCurrentThread()
            {
                return false;
            }

            @Override
            public void asyncExec(Runnable work)
            {
                Thread ui = new Thread(work, "test-ui"); //$NON-NLS-1$
                ui.setDaemon(true);
                ui.start();
            }
        };
    }

    private static BoundedUiCall.UiExecutor executor(boolean uiThread, boolean runs)
    {
        return new BoundedUiCall.UiExecutor()
        {
            @Override
            public boolean isCurrentThread()
            {
                return uiThread;
            }

            @Override
            public void asyncExec(Runnable work)
            {
                if (runs)
                {
                    work.run();
                }
            }
        };
    }

    /** A changed text editor on {@code path}; {@code text} is its document, {@code null} for none. */
    private static ITextEditor editor(String path, String text)
    {
        var editor = mock(ITextEditor.class);
        var input = mock(IEditorInput.class);
        var file = mock(IFile.class);
        var project = mock(IProject.class);
        var documents = mock(IDocumentProvider.class);
        var full = new Path(path);
        when(project.getName()).thenReturn(full.segment(0));
        when(file.getProject()).thenReturn(project);
        when(file.getFullPath()).thenReturn(full);
        when(file.getFileExtension()).thenReturn(full.getFileExtension());
        when(input.getAdapter(IFile.class)).thenReturn(file);
        when(editor.getEditorInput()).thenReturn(input);
        when(editor.getDocumentProvider()).thenReturn(documents);
        when(documents.getDocument(any())).thenReturn(text == null ? null : new Document(text));
        return editor;
    }

    /** An Xtext editor answering like {@code like}. */
    private static XtextEditor xtext(ITextEditor like)
    {
        IEditorInput input = like.getEditorInput();
        IDocumentProvider documents = like.getDocumentProvider();
        var editor = mock(XtextEditor.class);
        when(editor.getEditorInput()).thenReturn(input);
        when(editor.getDocumentProvider()).thenReturn(documents);
        return editor;
    }

    private static WorkbenchModuleEditors.Buffer buffer(String path, String text)
    {
        return new WorkbenchModuleEditors.Buffer(URI.createPlatformResourceURI(path, true), text);
    }

    /** A workbench whose windows hold pages with these changed editors, one array per page. */
    private static Supplier<IWorkbench> workbench(IEditorPart[]... pages)
    {
        var workbench = mock(IWorkbench.class);
        var first = mock(IWorkbenchWindow.class);
        var second = mock(IWorkbenchWindow.class);
        var pageMocks = new IWorkbenchPage[pages.length];
        for (int i = 0; i < pages.length; i++)
        {
            pageMocks[i] = mock(IWorkbenchPage.class);
            when(pageMocks[i].getDirtyEditors()).thenReturn(pages[i]);
        }
        // The first window holds every page but the last; the second window holds the last.
        when(first.getPages()).thenReturn(java.util.Arrays.copyOf(pageMocks, pages.length - 1));
        when(second.getPages()).thenReturn(new IWorkbenchPage[] { pageMocks[pages.length - 1] });
        when(workbench.getWorkbenchWindows()).thenReturn(new IWorkbenchWindow[] { first, second });
        return () -> workbench;
    }

    @Test
    public void theChangedModuleEditorsOfTheGuardedProjectsAreListedWithTheirText()
    {
        String calc = "/Base/src/CommonModules/Calc/Module.bsl"; //$NON-NLS-1$
        String empty = "/Base/src/CommonModules/Empty/Module.bsl"; //$NON-NLS-1$
        String inner = "/Base/src/CommonModules/Inner/Module.bsl"; //$NON-NLS-1$
        String wrapped = "/Base/src/CommonModules/Wrapped/Module.bsl"; //$NON-NLS-1$
        String form = "/Base/src/CommonModules/Form/Module.bsl"; //$NON-NLS-1$
        ITextEditor typed = editor(calc, "// unsaved\n"); //$NON-NLS-1$
        // A second editor of the same module holds a buffer of its own: both are listed.
        ITextEditor clone = editor(calc, "// other\n"); //$NON-NLS-1$
        ITextEditor noDocument = editor(empty, null);
        ITextEditor foreign = editor("/Other/src/CommonModules/Calc/Module.bsl", "// foreign\n"); //$NON-NLS-1$ //$NON-NLS-2$
        ITextEditor metadata = editor("/Base/src/CommonModules/Calc/Calc.mdo", "<mdo/>"); //$NON-NLS-1$ //$NON-NLS-2$
        // An editor embedding a module editor adapts to it, as an Xtext editor or a text editor; one that is no text
        // editor at all is skipped.
        // Every mock is built before it is handed to a stubbing call: building one inside thenReturn breaks Mockito.
        XtextEditor embedded = xtext(editor(inner, "// inner\n")); //$NON-NLS-1$
        IEditorPart embedding = mock(IEditorPart.class);
        when(embedding.getAdapter(XtextEditor.class)).thenReturn(embedded);
        ITextEditor adapted = editor(wrapped, "// wrapped\n"); //$NON-NLS-1$
        IEditorPart wrapper = mock(IEditorPart.class);
        when(wrapper.getAdapter(ITextEditor.class)).thenReturn(adapted);
        IEditorPart picture = mock(IEditorPart.class);
        // A text editor of its own, on a metadata file, that embeds a module editor: the embedded one is listed.
        ITextEditor container = editor("/Base/src/CommonModules/Form/Form.mdo", "<form/>"); //$NON-NLS-1$ //$NON-NLS-2$
        XtextEditor formModule = xtext(editor(form, "// form\n")); //$NON-NLS-1$
        when(container.getAdapter(XtextEditor.class)).thenReturn(formModule);
        // Three pages over two windows.
        Supplier<IWorkbench> workbench = workbench(new IEditorPart[] { typed, foreign }, new IEditorPart[] { clone,
            noDocument, metadata }, new IEditorPart[] { embedding, wrapper, picture, container });

        List<WorkbenchModuleEditors.Buffer> expected = List.of(buffer(calc, "// unsaved\n"), buffer(calc, "// other\n"), //$NON-NLS-1$ //$NON-NLS-2$
            buffer(empty, null), buffer(inner, "// inner\n"), buffer(wrapped, "// wrapped\n"), buffer(form, "// form\n")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(expected, WorkbenchModuleEditors.fromWorkbench(GUARDED, uiThread(), 10_000, workbench));
        assertEquals(expected, WorkbenchModuleEditors.fromWorkbench(GUARDED, executor(true, true), 1_000, workbench));
        verify(foreign, never()).getDocumentProvider();
        verify(metadata, never()).getDocumentProvider();
    }

    @Test
    public void noDisplayATimeoutAndAFailingListingAllThrow()
    {
        // No workbench display at all.
        assertThrows(IllegalStateException.class,
            () -> WorkbenchModuleEditors.fromWorkbench(GUARDED, null, 20, workbench(new IEditorPart[0])));
        // The UI never runs the listing within the wait.
        var late = assertThrows(IllegalStateException.class,
            () -> WorkbenchModuleEditors.fromWorkbench(GUARDED, executor(false, false), 20, workbench(new IEditorPart[0])));
        assertTrue(late.getMessage(), late.getMessage().endsWith("TIMED_OUT"));
        // The listing runs but fails: on a UI thread of its own, where nothing but the listing's own record can carry
        // the failure back, and inline when the caller is the UI thread.
        var failed = assertThrows(IllegalStateException.class,
            () -> WorkbenchModuleEditors.fromWorkbench(GUARDED, uiThread(), 10_000, NO_WORKBENCH));
        assertTrue(failed.getMessage(), failed.getMessage().endsWith("COMPLETED"));
        assertThrows(IllegalStateException.class,
            () -> WorkbenchModuleEditors.fromWorkbench(GUARDED, executor(true, true), 1_000, NO_WORKBENCH));
    }

    /** A class that cannot load while one editor is read is a failure of the listing, not a missing editor. */
    @Test
    public void aLinkageErrorWhileReadingAnEditorThrows()
    {
        IEditorPart broken = mock(IEditorPart.class);
        when(broken.getAdapter(ITextEditor.class)).thenThrow(new NoClassDefFoundError("org/example/Missing")); //$NON-NLS-1$
        Supplier<IWorkbench> workbench = workbench(new IEditorPart[] {
            editor("/Base/src/CommonModules/Calc/Module.bsl", "// unsaved\n"), broken }); //$NON-NLS-1$ //$NON-NLS-2$
        var failed = assertThrows(IllegalStateException.class,
            () -> WorkbenchModuleEditors.fromWorkbench(GUARDED, uiThread(), 10_000, workbench));
        assertTrue(failed.getMessage(), failed.getMessage().endsWith("COMPLETED"));
        assertThrows(IllegalStateException.class,
            () -> WorkbenchModuleEditors.fromWorkbench(GUARDED, executor(true, true), 1_000, workbench));
    }
}
