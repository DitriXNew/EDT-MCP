/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.xmi.XMLResource;

import com._1c.g5.modeling.xml.AbstractXmlResource;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.core.provider.IResourceContentImporter;
import com._1c.g5.v8.dt.core.provider.NoopLazyLinkerProvider;
import com._1c.g5.v8.dt.core.resource.IDtProjectAware;
import com._1c.g5.v8.dt.platform.version.Version;

/** Loads a source resource with the same project context and options as the EDT importer. */
final class FormSourceLoader
{
    private FormSourceLoader() { }

    static String load(IProject project, IBmModel model, Resource resource, InputStream in, Version version)
    {
        prepare(project, resource);
        Map<Object, Object> options = new HashMap<>();
        if (resource instanceof XMLResource xml)
        {
            options.putAll(xml.getDefaultLoadOptions());
        }
        if (version != null)
        {
            options.put(IResourceContentImporter.PLATFORM_VERSION, version);
        }
        return BmTransactions.read(model, "CheckFormSource", (tx, monitor) -> //$NON-NLS-1$
        {
            try
            {
                resource.load(in, options);
                return null;
            }
            catch (IOException e)
            {
                return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
        });
    }

    /** Mirrors the importer: no linking during the load, and the resource knows its project. */
    private static void prepare(IProject project, Resource resource)
    {
        if (resource instanceof AbstractXmlResource xml)
        {
            xml.setLinker(NoopLazyLinkerProvider.get());
        }
        if (resource instanceof IDtProjectAware aware)
        {
            EdtAccess.Projects plugin = EdtAccess.projects();
            IDtProjectManager manager = plugin == null ? null : plugin.getDtProjectManager();
            IDtProject dtProject = manager == null ? null : manager.getDtProject(project);
            if (dtProject != null)
            {
                aware.setDtProject(dtProject);
            }
        }
    }
}
