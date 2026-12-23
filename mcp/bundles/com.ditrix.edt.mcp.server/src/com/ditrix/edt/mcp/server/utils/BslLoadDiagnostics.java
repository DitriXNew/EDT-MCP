/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;

import com.ditrix.edt.mcp.server.host.Log;

final class BslLoadDiagnostics
{
    private BslLoadDiagnostics()
    {
    }

    /**
     * The status for a failed {@code getResource}: a module that is simply ABSENT is not a failure
     * (the three checks above already treat "nothing to load" as a warning, and this method's
     * contract is to answer {@code null}), so it logs at WARNING with no stack. A load that failed
     * for any OTHER reason keeps its ERROR and its stack - the demotion is decided by whether the
     * resource EXISTS, never by the exception's class.
     *
     * @param resourceExists whether the URI names a resource that is actually there
     * @param uri the module URI the load was attempted for
     * @param e the exception the load threw
     * @return the status to emit
     */
    static IStatus moduleLoadStatus(boolean resourceExists, URI uri, Exception e)
    {
        if (resourceExists)
        {
            String inactive = inactiveModel(e);
            if (inactive != null)
            {
                // The project's model is closing or reloading; callers retry, nothing is broken.
                return new Status(IStatus.WARNING, Log.pluginId(),
                    "BSL module skipped while its project model reloads: " + uri + " (" + inactive + ")", null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
            if (PlatformFailures.isContextRestartArtifact(e))
            {
                // EDT is re-indexing the project: transient, and not the module's failure.
                return new Status(IStatus.WARNING, Log.pluginId(),
                    "BSL module skipped while EDT restarts its project context: " + uri, e); //$NON-NLS-1$
            }
            return new Status(IStatus.ERROR, Log.pluginId(), "Failed to load BSL module: " + uri, e); //$NON-NLS-1$
        }
        return new Status(IStatus.WARNING, Log.pluginId(), "BSL module does not exist: " + uri, null); //$NON-NLS-1$
    }

    /** The platform's "model ... is not active" refusal anywhere in the cause chain, else null. */
    private static String inactiveModel(Throwable e)
    {
        for (Throwable t = e; t != null && t.getCause() != t; t = t.getCause())
        {
            String message = t.getMessage();
            if (t instanceof IllegalStateException && message != null && message.contains("associated with model") //$NON-NLS-1$
                && message.endsWith("is not active")) //$NON-NLS-1$
            {
                return message;
            }
        }
        return null;
    }

    /**
     * Asks the resource set's own URI converter whether {@code uri} names something that exists -
     * the same question, about the same URI, that the failed load asked. A probe that cannot answer
     * reports {@code true} so the caller stays LOUD: an unknown state must never silence an error.
     *
     * @param resourceSet the resource set the load was attempted on
     * @param uri the module URI
     * @return whether the resource exists ({@code true} also when the probe itself failed)
     */
    static boolean uriExists(ResourceSet resourceSet, URI uri)
    {
        try
        {
            return resourceSet.getURIConverter().exists(uri, null);
        }
        catch (RuntimeException probeFailed) // NOSONAR an unanswerable probe must not silence the error
        {
            return true;
        }
    }
}
