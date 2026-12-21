/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.debug.core.model.BslModuleReference;
import com._1c.g5.v8.dt.debug.core.model.IBslModuleLocator;
import com._1c.g5.v8.dt.debug.model.base.data.BSLModuleIdInternal;
import com._1c.g5.wiring.ServiceAccess;
import com.ditrix.edt.mcp.server.host.Log;

/**
 * Names a profiled module by its {@code fqn} + {@code moduleType}: EDT records a module by its owner's id and
 * the module property's id, and the debug module locator turns them into the module's file.
 */
public final class ProfilingModules
{
    /** Resolves a measured module; {@code null} when the module is not an addressable module of the workspace. */
    @FunctionalInterface
    public interface Resolver
    {
        /**
         * @param project the measured project, may be {@code null}
         * @param id EDT's module id, may be {@code null}
         * @return the module's address, or {@code null}
         */
        ModuleAddressAnswer resolve(IProject project, BSLModuleIdInternal id);
    }

    /** Resolves nothing: every module keeps EDT's label. */
    public static final Resolver NONE = (project, id) -> null;

    private ProfilingModules()
    {
    }

    /** @return a resolver over EDT's module locator, caching per module; {@link #NONE} without the locator */
    public static Resolver workspace()
    {
        IBslModuleLocator locator = ServiceAccess.get(IBslModuleLocator.class);
        if (locator == null)
        {
            return NONE;
        }
        Map<List<String>, Optional<ModuleAddressAnswer>> cache = new HashMap<>();
        return (project, id) -> {
            if (project == null || id == null || id.getObjectID() == null || id.getPropertyID() == null)
            {
                return null;
            }
            return cache.computeIfAbsent(List.of(project.getName(), id.getObjectID(), id.getPropertyID()),
                key -> Optional.ofNullable(lookup(locator, project, id))).orElse(null);
        };
    }

    private static ModuleAddressAnswer lookup(IBslModuleLocator locator, IProject project, BSLModuleIdInternal id)
    {
        BmModelResolver.Resolution model = BmModelResolver.resolve(project);
        if (!model.isAvailable())
        {
            return null;
        }
        try
        {
            URI uri = BmTransactions.read(model.getModel(), "ProfilingModuleAddress", (tx, monitor) -> { //$NON-NLS-1$
                Module module = locator.getModule(
                    new BslModuleReference(id.getObjectID(), id.getPropertyID(), project), false);
                return module == null ? null : EcoreUtil.getURI(module);
            });
            return ofUri(uri);
        }
        catch (RuntimeException e)
        {
            // A removed object or a module property EDT no longer declares: the row keeps EDT's label.
            Log.debug("Profiled module " + id.getObjectID() + '/' + id.getPropertyID() + " is not resolved: " + e); //$NON-NLS-1$ //$NON-NLS-2$
            return null;
        }
    }

    /**
     * @param uri a module's platform resource URI, e.g. {@code platform:/resource/P/src/CommonModules/C/Module.bsl#/0}
     * @return the module's address, or {@code null} for any other URI or a file outside the metadata tree
     */
    static ModuleAddressAnswer ofUri(URI uri)
    {
        if (uri == null || !uri.isPlatformResource() || uri.segmentCount() < 3)
        {
            return null;
        }
        String path = URI.decode(String.join("/", uri.segmentsList().subList(2, uri.segmentCount()))); //$NON-NLS-1$
        ModuleAddressAnswer answer = ModuleAddressAnswer.ofPath(path);
        return answer.outsideMetadata() ? null : answer;
    }
}
