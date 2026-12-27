// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.git;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import org.eclipse.emf.common.util.URI;
import org.eclipse.xtext.resource.IExternalContentSupport.IExternalContentProvider;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.ui.editor.IDirtyStateManagerExtension;

import com.ditrix.edt.mcp.server.utils.WorkbenchModuleEditors;

/**
 * Stands for EDT's dirty-state manager, bound to the BSL language the way production looks it up, and for the
 * workbench's changed editors, which list none until {@link #changedInWorkbench} says so.
 */
public final class ModuleEditors implements AutoCloseable
{
    private static final String BSL = "bsl";

    private final Object previous;
    private final IResourceServiceProvider services = mock(IResourceServiceProvider.class);
    private volatile List<URI> unsaved = List.of();
    private final Map<URI, String> texts = new ConcurrentHashMap<>();
    private final List<WorkbenchModuleEditors.Buffer> workbench = new CopyOnWriteArrayList<>();
    private volatile RuntimeException workbenchFailure;

    private ModuleEditors()
    {
        var manager = mock(IExternalContentProvider.class,
            withSettings().extraInterfaces(IDirtyStateManagerExtension.class));
        when(((IDirtyStateManagerExtension)manager).getDirtyResourceURIs()).thenAnswer(call -> unsaved);
        when(manager.hasContent(any())).thenAnswer(call -> unsaved.contains(call.getArgument(0)));
        when(manager.getContent(any())).thenAnswer(call -> texts.get(call.getArgument(0)));
        var actual = mock(IExternalContentProvider.class);
        when(actual.getContent(any())).thenAnswer(call -> texts.get(call.getArgument(0)));
        when(manager.getActualContentProvider()).thenReturn(actual);
        bind(manager);
        WorkbenchModuleEditors.replaceForTest(projects -> {
            if (workbenchFailure != null)
            {
                throw workbenchFailure;
            }
            return List.copyOf(workbench);
        });
        previous = IResourceServiceProvider.Registry.INSTANCE.getExtensionToFactoryMap().put(BSL, services);
    }

    /** No editor holds unsaved text until {@link #unsaved} says so. */
    public static ModuleEditors install()
    {
        return new ModuleEditors();
    }

    /** @param paths workspace paths of the files whose editors hold unsaved text, {@code /Project/src/...} */
    public void unsaved(String... paths)
    {
        unsaved = Stream.of(paths).map(path -> URI.createPlatformResourceURI(path, true)).toList();
    }

    /** @param path workspace path of a file listed by {@link #unsaved}; {@code text} is what its editor holds */
    public void text(String path, String text)
    {
        texts.put(URI.createPlatformResourceURI(path, true), text);
    }

    /**
     * One more editor the workbench marks as changed, while the dirty-state manager need not list it; a second call on
     * the same path is a second editor of that module.
     *
     * @param path workspace path, {@code /Project/src/...}; {@code text} is what its document holds, {@code null} for none
     */
    public void changedInWorkbench(String path, String text)
    {
        workbench.add(new WorkbenchModuleEditors.Buffer(URI.createPlatformResourceURI(path, true), text));
    }

    /** The workbench cannot list its editors: {@code failure} is thrown; {@code null} answers again. */
    public void workbenchFails(RuntimeException failure)
    {
        workbenchFailure = failure;
    }

    /** What the BSL language answers for its content provider; {@code null} when none is bound. */
    public void bind(IExternalContentProvider provider)
    {
        when(services.get(IExternalContentProvider.class)).thenReturn(provider);
    }

    @Override
    public void close()
    {
        WorkbenchModuleEditors.replaceForTest(null);
        var map = IResourceServiceProvider.Registry.INSTANCE.getExtensionToFactoryMap();
        if (previous == null)
        {
            map.remove(BSL);
        }
        else
        {
            map.put(BSL, previous);
        }
    }
}
