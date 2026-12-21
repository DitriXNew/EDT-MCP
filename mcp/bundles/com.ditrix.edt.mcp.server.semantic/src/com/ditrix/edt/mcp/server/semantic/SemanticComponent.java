// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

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
    private static final AtomicReference<KeywordSearchService> GUI_SERVICE = new AtomicReference<>();
    static KeywordSearchService guiService() { return GUI_SERVICE.get(); }
    private SemanticHost host;
    private KeywordSearchService search;
    private IResourceChangeListener listener;
    private ServiceRegistration<SemanticSearchService> registration;

    public void bindHost(SemanticHost value) { host = value; }

    public void activate(BundleContext context)
    {
        search = new KeywordSearchService(host, Platform.getStateLocation(context.getBundle()).toFile().toPath(),
            host.kind() == SemanticHost.Kind.GUI ? SemanticPreferences.settings(SemanticPreferences.node())
                : SemanticSettings.from(System.getenv()));
        if (host.kind() == SemanticHost.Kind.GUI) {
            search.currentSettings(() -> SemanticPreferences.settings(SemanticPreferences.node()));
            GUI_SERVICE.set(search);
        }
        try {
            var service = search;
            listener = event -> resourcesChanged(event, service);
            ResourcesPlugin.getWorkspace().addResourceChangeListener(listener, IResourceChangeEvent.POST_CHANGE);
            registration = context.registerService(SemanticSearchService.class, search, null);
        }
        catch (RuntimeException e) {
            GUI_SERVICE.set(null);
            try { removeListener(); } finally { search.close(); search = null; }
            throw e;
        }
    }

    /** Tells the service which projects and configured folder files a workspace change touched. */
    private static void resourcesChanged(IResourceChangeEvent event, KeywordSearchService service) {
        if (event.getDelta() == null) { return; }
        var projects = new java.util.HashSet<String>();
        var files = new java.util.HashSet<java.nio.file.Path>();
        try {
            event.getDelta().accept(delta -> visit(delta, service, projects, files));
        } catch (org.eclipse.core.runtime.CoreException e) { return; }
        if (!projects.isEmpty()) { service.changed(projects, files); service.fireChanged(); }
    }

    private static boolean visit(IResourceDelta delta, KeywordSearchService service, Set<String> projects,
        Set<java.nio.file.Path> files) {
        var resource = delta.getResource();
        if (resource.getType() == IResource.PROJECT && (delta.getKind() != IResourceDelta.CHANGED
            || (delta.getFlags() & IResourceDelta.OPEN) != 0)) {
            projects.add(resource.getName());
        }
        if (resource.getType() == IResource.FILE && resource.getProject() != null
            && (delta.getKind() != IResourceDelta.CHANGED || (delta.getFlags() & IResourceDelta.CONTENT) != 0)) {
            fileChanged(resource, service, projects, files);
        }
        return true;
    }

    private static void fileChanged(IResource resource, KeywordSearchService service, Set<String> projects,
        Set<java.nio.file.Path> files) {
        var project = resource.getProject().getName();
        var location = resource.getLocation();
        var path = location == null ? null : location.toFile().toPath();
        boolean folderFile = service.configuredFolderFile(resource.getFileExtension(), path, project);
        if (folderFile) { files.add(path); }
        if (folderFile || "bsl".equalsIgnoreCase(resource.getFileExtension())
            || "mdo".equalsIgnoreCase(resource.getFileExtension())) {
            projects.add(project);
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
        GUI_SERVICE.set(null);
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
