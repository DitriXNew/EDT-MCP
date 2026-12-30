// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.io.IOException;
import java.io.InputStream;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.Path;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.URIConverter;
import org.eclipse.emf.ecore.resource.URIHandler;
import org.eclipse.xtext.resource.IExternalContentSupport;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.ui.editor.IDirtyStateManagerExtension;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/**
 * Which text the BSL read tools parse when an open editor holds unsaved changes of a module: the
 * SAVED file, as read_module_source, the contentHash and the write tools see it, and the answer says
 * that the editor differs. A resource set from EDT's provider would otherwise parse such a module from
 * the editor's last reconciled buffer, while the tools cut source lines from the saved file. The choice
 * lives in this class alone, so it can be switched to the editor's text.
 */
public final class SavedModuleSource
{
    /** What a write tool answers when {@link #changedInWorkbench(Collection)} throws; the tool adds what it did not do. */
    public static final String EDITORS_UNVERIFIED = "EDT did not answer in time whether an open editor has unsaved " //$NON-NLS-1$
        + "changes. Retry once its window responds"; //$NON-NLS-1$

    private static final ThreadLocal<Scope> SCOPE = new ThreadLocal<>();

    private SavedModuleSource()
    {
    }

    /** The modules a read parsed, those of them an editor held unsaved changes of, and how that is asked. */
    private record Scope(Set<URI> parsed, Set<String> unsaved, Predicate<URI> editorHasUnsavedChanges)
    {
    }

    /**
     * Runs a tool read on the calling thread so that the module parses it makes read saved files; when
     * one of those modules has unsaved changes in an open editor, the answer says so. A read nested in
     * another one joins it. A {@code null} answer passes through.
     *
     * @param read the read
     * @return its answer, with the note when an editor holds unsaved changes of a parsed module
     */
    public static String noteUnsavedEditors(Supplier<String> read)
    {
        // No editor exists in the headless host: its reads stay exactly as they were.
        return HostKind.current() == HostKind.HEADLESS ? read.get()
            : noteUnsavedEditors(read, SavedModuleSource::editorHasUnsavedChanges);
    }

    /** Seam: {@code editorHasUnsavedChanges} stands for EDT's dirty-state manager. */
    static String noteUnsavedEditors(Supplier<String> read, Predicate<URI> editorHasUnsavedChanges)
    {
        if (SCOPE.get() != null)
        {
            return read.get();
        }
        Scope scope = new Scope(ConcurrentHashMap.newKeySet(), new ConcurrentSkipListSet<>(), editorHasUnsavedChanges);
        SCOPE.set(scope);
        String answer;
        try
        {
            answer = read.get();
        }
        finally
        {
            SCOPE.remove();
        }
        // Asked once and after the read: the UI thread may be waiting for a BM transaction the read was in.
        if (answer != null)
        {
            changedParsedModules(scope.parsed()).forEach(uri -> scope.unsaved().add(uri.toPlatformString(true)));
        }
        return withNote(answer, scope.unsaved());
    }

    /** A workbench that does not answer in time costs a read its note, not its answer. */
    private static List<URI> changedParsedModules(Set<URI> parsed)
    {
        try
        {
            return changedInWorkbench(parsed, WorkbenchModuleEditors.NOTE_WAIT_MILLIS);
        }
        catch (RuntimeException | LinkageError e)
        {
            Log.warning("Cannot tell whether an editor holds unsaved changes of a module that was read: " //$NON-NLS-1$
                + e.getMessage());
            return List.of();
        }
    }

    /**
     * Makes {@code resourceSet} read every BSL module from its saved file when called inside
     * {@link #noteUnsavedEditors}; elsewhere it changes nothing. The set must be one the caller owns
     * (EDT's provider builds a new one per request).
     *
     * @param resourceSet the request's resource set
     */
    public static void readSavedText(ResourceSet resourceSet)
    {
        Scope scope = SCOPE.get();
        if (scope == null || resourceSet == null)
        {
            return;
        }
        URIConverter converter = resourceSet.getURIConverter();
        List<URIHandler> handlers = converter == null ? null : converter.getURIHandlers();
        if (handlers == null || !handlers.isEmpty() && handlers.get(0) instanceof SavedTextHandler)
        {
            return;
        }
        try
        {
            handlers.add(0, new SavedTextHandler(List.copyOf(handlers), scope));
        }
        catch (RuntimeException e)
        {
            // A set whose handlers cannot be changed keeps EDT's own choice of text.
            Log.warning("Cannot make the resource set read saved BSL files: " + e); //$NON-NLS-1$
        }
    }

    /** Direct file reads bypass the resource set and must register the saved module themselves. */
    public static void readingSavedFile(IFile file)
    {
        Scope scope = SCOPE.get();
        if (scope != null) recordEditor(scope, BslModuleModels.moduleUri(file));
    }

    private static void recordEditor(Scope scope, URI uri)
    {
        scope.parsed().add(uri);
        if (scope.editorHasUnsavedChanges().test(uri)) scope.unsaved().add(uri.toPlatformString(true));
    }

    static String withNote(String answer, Set<String> unsaved)
    {
        if (answer == null || unsaved.isEmpty())
        {
            return answer;
        }
        String modules = String.join(", ", new TreeSet<>(unsaved)); //$NON-NLS-1$
        String note = "An open editor has unsaved changes in " + modules //$NON-NLS-1$
            + "; this answer shows the saved file. Save the editor to read its text."; //$NON-NLS-1$
        // A JSON payload keeps the note inside its object; a Markdown answer gets a blockquote.
        String json = ToolResult.appendNote(answer, note);
        return json != null ? json : answer + "\n\n> **Unsaved editor changes:** " + note + "\n"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** EDT's dirty-state manager, through the BSL language's content provider; false when absent. */
    static boolean editorHasUnsavedChanges(URI uri)
    {
        try
        {
            return hasEditorContent(uri);
        }
        catch (RuntimeException | LinkageError e)
        {
            // No dirty-state manager is bound for this language: no editor can hold unsaved changes.
            return false;
        }
    }

    /**
     * A batch edit may not silently treat an editor check that threw as a clean editor. Never waits for the UI thread,
     * so it may run under a workspace rule; {@link #changedInWorkbench(Collection)} finds the editors it misses.
     */
    public static boolean dirtyForWrite(IFile file)
    {
        return HostKind.current() != HostKind.HEADLESS && hasEditorContent(BslModuleModels.moduleUri(file));
    }

    /**
     * Those of {@code files} an open editor holds with text that is not saved, as the workbench tells it. Xtext keeps
     * one editor per module, which {@link #dirtyForWrite} asks, and forgets the module when that editor closes, even
     * while a clone of it still holds the text (#1684). Throws when the workbench cannot answer in time, so that no
     * caller takes that for clean. Waits for the UI thread: call it before a workspace rule or a BM transaction is taken.
     */
    public static Set<IFile> changedInWorkbench(Collection<IFile> files)
    {
        if (HostKind.current() == HostKind.HEADLESS)
        {
            return Set.of();
        }
        Map<URI, IFile> modules = new LinkedHashMap<>();
        files.forEach(file -> modules.put(BslModuleModels.moduleUri(file), file));
        Set<IFile> changed = new LinkedHashSet<>();
        changedInWorkbench(modules.keySet(), WorkbenchModuleEditors.GUARD_WAIT_MILLIS)
            .forEach(uri -> changed.add(modules.get(uri)));
        return changed;
    }

    private static List<URI> changedInWorkbench(Set<URI> modules, long waitMillis)
    {
        if (modules.isEmpty() || !WorkbenchModuleEditors.running())
        {
            return List.of();
        }
        Set<String> projects = modules.stream().map(SavedModuleSource::projectOf).collect(Collectors.toSet());
        return unsaved(WorkbenchModuleEditors.changed(projects, waitMillis), modules::contains);
    }

    /** The modules among {@code buffers} whose text is not the saved one. */
    private static List<URI> unsaved(List<WorkbenchModuleEditors.Buffer> buffers, Predicate<URI> wanted)
    {
        return buffers.stream().filter(buffer -> wanted.test(buffer.uri()))
            .filter(buffer -> !textMatchesSavedFile(buffer.uri(), buffer.text()))
            .map(WorkbenchModuleEditors.Buffer::uri).toList();
    }

    /**
     * The BSL modules of {@code projects} whose open editors hold unsaved text, from any thread and without the UI.
     * For a windowed host: a dirty-state manager that is missing or cannot list its files throws, and so does a
     * workbench that cannot list its changed editors in time, so that no caller takes either for clean. Both are asked:
     * Xtext keeps one editor per module and forgets the module when that editor closes, even while a clone of it still
     * holds the text. Xtext lists an editor once an edit might start (content assist is enough), so an editor whose text
     * equals the saved file is left out; editors of other projects are neither read nor compared.
     */
    public static List<URI> dirtyModuleUris(Set<String> projects)
    {
        IExternalContentSupport.IExternalContentProvider provider = editorContent(BslModuleUtils.BSL_LOOKUP_URI);
        if (!(provider instanceof IDirtyStateManagerExtension manager))
        {
            throw new IllegalStateException("The BSL language has no dirty-state manager that lists its files"); //$NON-NLS-1$
        }
        Set<URI> dirty = new LinkedHashSet<>();
        manager.getDirtyResourceURIs().stream().filter(uri -> isGuardedModule(projects, uri))
            .filter(uri -> !editorMatchesSavedFile(provider, uri)).forEach(dirty::add);
        dirty.addAll(unsaved(WorkbenchModuleEditors.changed(projects, WorkbenchModuleEditors.GUARD_WAIT_MILLIS),
            uri -> isGuardedModule(projects, uri)));
        return List.copyOf(dirty);
    }

    private static boolean isGuardedModule(Set<String> projects, URI uri)
    {
        return isBslModule(uri) && projects.contains(projectOf(uri));
    }

    private static String projectOf(URI module)
    {
        return new Path(module.toPlatformString(true)).segment(0);
    }

    /**
     * True only when the text the editor holds now equals the saved file, a UTF-8 BOM aside; anything else keeps the
     * editor. The manager's own {@code getContent} is the copy Xtext took at its last state update, which typing in a
     * method body does not refresh; the actual content provider reads the editor's document.
     */
    private static boolean editorMatchesSavedFile(IExternalContentSupport.IExternalContentProvider provider, URI uri)
    {
        try
        {
            IExternalContentSupport.IExternalContentProvider actual = provider.getActualContentProvider();
            return textMatchesSavedFile(uri, actual == null ? null : actual.getContent(uri));
        }
        catch (Exception e)
        {
            return false;
        }
    }

    /** True only when {@code editor} equals the saved file of {@code uri}, a UTF-8 BOM aside. */
    private static boolean textMatchesSavedFile(URI uri, String editor)
    {
        try
        {
            IFile file = editor == null ? null : ProjectContext.workspaceFile(new Path(uri.toPlatformString(true)));
            if (file == null || !file.exists())
            {
                return false;
            }
            return withoutBom(editor).equals(BslModuleText.readSavedTextStrict(file));
        }
        catch (Exception e)
        {
            return false;
        }
    }

    private static String withoutBom(String text)
    {
        return text.startsWith("\uFEFF") ? text.substring(1) : text; //$NON-NLS-1$
    }

    private static boolean hasEditorContent(URI uri)
    {
        IExternalContentSupport.IExternalContentProvider provider = editorContent(uri);
        return provider != null && provider.hasContent(uri);
    }

    private static IExternalContentSupport.IExternalContentProvider editorContent(URI uri)
    {
        IResourceServiceProvider services = IResourceServiceProvider.Registry.INSTANCE.getResourceServiceProvider(uri);
        return services == null ? null : services.get(IExternalContentSupport.IExternalContentProvider.class);
    }

    static boolean isBslModule(URI uri)
    {
        return uri != null && uri.isPlatformResource() && "bsl".equals(uri.fileExtension()); //$NON-NLS-1$
    }

    /**
     * Reads BSL modules from the file on disk instead of from an editor's unsaved buffer, without
     * refreshing the workspace; every other operation, and every other URI, goes to the handler the set
     * used before.
     */
    static final class SavedTextHandler
        implements URIHandler
    {
        private final List<URIHandler> previous;
        private final Scope scope;

        SavedTextHandler(List<URIHandler> previous, Scope scope)
        {
            this.previous = previous;
            this.scope = scope;
        }

        @Override
        public boolean canHandle(URI uri)
        {
            return isBslModule(uri) && delegate(uri) != null;
        }

        @Override
        public InputStream createInputStream(URI uri, Map<?, ?> options) throws IOException
        {
            String path = uri.toPlatformString(true);
            recordEditor(scope, uri);
            IFile file = ProjectContext.workspaceFile(new Path(path));
            try
            {
                // force=true reads the bytes on disk even when the resource is out of sync, without a
                // refresh: that would take a scheduling rule inside the BM read, which writers enter holding one.
                return file.getContents(true);
            }
            catch (CoreException e)
            {
                throw new Resource.IOWrappedException(e);
            }
        }

        @Override
        public Map<String, ?> contentDescription(URI uri, Map<?, ?> options) throws IOException
        {
            return delegate(uri).contentDescription(uri, options);
        }

        @Override
        public java.io.OutputStream createOutputStream(URI uri, Map<?, ?> options) throws IOException
        {
            return delegate(uri).createOutputStream(uri, options);
        }

        @Override
        public void delete(URI uri, Map<?, ?> options) throws IOException
        {
            delegate(uri).delete(uri, options);
        }

        @Override
        public boolean exists(URI uri, Map<?, ?> options)
        {
            return delegate(uri).exists(uri, options);
        }

        @Override
        public Map<String, ?> getAttributes(URI uri, Map<?, ?> options)
        {
            return delegate(uri).getAttributes(uri, options);
        }

        @Override
        public void setAttributes(URI uri, Map<String, ?> attributes, Map<?, ?> options) throws IOException
        {
            delegate(uri).setAttributes(uri, attributes, options);
        }

        private URIHandler delegate(URI uri)
        {
            for (URIHandler handler : previous)
            {
                if (handler.canHandle(uri))
                {
                    return handler;
                }
            }
            return null;
        }
    }
}
