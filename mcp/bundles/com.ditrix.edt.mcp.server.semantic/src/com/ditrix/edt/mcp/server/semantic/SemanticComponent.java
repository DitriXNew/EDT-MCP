// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import org.eclipse.core.runtime.Platform;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceDelta;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.resources.IResource;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;
import com.ditrix.edt.mcp.server.semantic.api.SemanticHost;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService;

public final class SemanticComponent
{
    private SemanticHost host;
    private KeywordSearchService search;
    private IResourceChangeListener listener;
    private ServiceRegistration<SemanticSearchService> registration;

    public void bindHost(SemanticHost value) { host = value; }

    public void activate(BundleContext context)
    {
        search = new KeywordSearchService(host, Platform.getStateLocation(context.getBundle()).toFile().toPath(),
            SemanticSettings.from(System.getenv()));
        try {
            var service = search;
            listener = event -> {
                if (event.getDelta() == null) { return; }
                var projects = new java.util.HashSet<String>();
                try {
                    event.getDelta().accept(delta -> {
                        var resource = delta.getResource();
                        if (resource.getType() == IResource.PROJECT && (delta.getKind() != IResourceDelta.CHANGED
                            || (delta.getFlags() & IResourceDelta.OPEN) != 0)) {
                            projects.add(resource.getName());
                        }
                        if (resource.getType() == IResource.FILE && resource.getProject() != null &&
                            ("bsl".equalsIgnoreCase(resource.getFileExtension()) || "mdo".equalsIgnoreCase(resource.getFileExtension()))
                            && (delta.getKind() != IResourceDelta.CHANGED || (delta.getFlags() & IResourceDelta.CONTENT) != 0)) {
                            projects.add(resource.getProject().getName());
                        }
                        return true;
                    });
                } catch (org.eclipse.core.runtime.CoreException e) { return; }
                if (!projects.isEmpty()) { service.changed(projects); }
            };
            ResourcesPlugin.getWorkspace().addResourceChangeListener(listener, IResourceChangeEvent.POST_CHANGE);
            registration = context.registerService(SemanticSearchService.class, search, null);
        }
        catch (RuntimeException e) {
            try { removeListener(); } finally { search.close(); search = null; }
            throw e;
        }
    }

    private void removeListener() {
        if (listener != null) {
            ResourcesPlugin.getWorkspace().removeResourceChangeListener(listener);
            listener = null;
        }
    }

    public void deactivate()
    {
        try {
            removeListener();
        } finally {
            unregister();
        }
    }

    private void unregister() {
        try {
            if (registration != null) { registration.unregister(); registration = null; }
        } finally {
            if (search != null) { search.close(); search = null; }
        }
    }
}
