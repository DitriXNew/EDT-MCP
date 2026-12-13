/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.navigator;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.core.platform.IResourceLookup;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.wiring.ServiceAccess;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

/** Resolve Navigator objects through EDT, resource URIs and optional adapter methods in priority order. */
final class NavigatorProjects
{
    private NavigatorProjects() { }

    /**
     * Extracts the project from an EObject.
     *
     * <p>Tries multiple strategies:
     * <ol>
     *   <li>IResourceLookup service (preferred EDT way)</li>
     *   <li>Platform resource URI parsing</li>
     *   <li>BM URI scheme parsing (bm://projectName/...)</li>
     *   <li>V8ProjectManager service</li>
     * </ol>
     * </p>
     *
     * @param eObject the EObject
     * @return the project or null if not found
     */
    static IProject extractProject(EObject eObject) {
        if (eObject == null) {
            return null;
        }

        IProject project = lookup(eObject);
        if (project == null) {
            project = extractProjectFromUri(eObject);
        }
        return project != null ? project : fromV8Project(eObject);
    }

    private static IProject lookup(EObject eObject) {
        // Try 1: Use IResourceLookup service - the proper EDT way
        try {
            IResourceLookup resourceLookup = ServiceAccess.get(IResourceLookup.class);
            if (resourceLookup != null) {
                IProject project = resourceLookup.getProject(eObject);
                if (project != null && project.exists()) {
                    return project;
                }
            }
        } catch (Exception e) {
            Log.debug("IResourceLookup failed, trying other methods");
        }
        return null;
    }

    private static IProject fromV8Project(EObject eObject) {
        // Try 3: Use V8ProjectManager
        try {
            IV8ProjectManager v8ProjectManager = EdtAccess.projects().getV8ProjectManager();
            if (v8ProjectManager != null) {
                IV8Project v8Project = v8ProjectManager.getProject(eObject);
                if (v8Project != null) {
                    return v8Project.getProject();
                }
            }
        } catch (Exception e) {
            Log.debug("V8ProjectManager failed for project lookup");
        }

        return null;
    }

    /**
     * Extracts the project from an EObject's resource URI.
     *
     * @param eObject the EObject
     * @return the project or null
     */
    private static IProject extractProjectFromUri(EObject eObject) {
        if (eObject.eResource() == null || eObject.eResource().getURI() == null) {
            return null;
        }

        URI uri = eObject.eResource().getURI();

        // Try platform string first
        String uriPath = uri.toPlatformString(true);
        if (uriPath != null && uriPath.length() > 1) {
            String projectName = uriPath.split("/")[1];
            IProject project = ProjectContext.of(projectName).project();
            if (project != null && project.exists()) {
                return project;
            }
        }

        return fromBmUri(uri);
    }

    private static IProject fromBmUri(URI uri) {
        // Try BM URI scheme
        String uriString = uri.toString();
        if (uriString.startsWith(NavigatorConstants.BM_URI_SCHEME)) {
            // Format: bm://projectName/...
            String[] parts = uriString.substring(NavigatorConstants.BM_URI_SCHEME.length()).split("/");
            if (parts.length > 0) {
                IProject project = ProjectContext.of(parts[0]).project();
                if (project != null && project.exists()) {
                    return project;
                }
            }
        }

        return null;
    }

    /**
     * Extracts the project from any element type.
     * Handles IProject, EObject, and wrapper objects.
     *
     * @param element the element (IProject, EObject, or wrapper)
     * @return the project or null
     */
    static IProject extractProjectFromElement(Object element) {
        if (element == null) {
            return null;
        }

        // Direct project
        if (element instanceof IProject project) {
            return project;
        }

        if (element instanceof NavigatorFolder folder) {
            return folder.getProject();
        }

        // EObject
        if (element instanceof EObject eObject) {
            return extractProject(eObject);
        }

        // Try to unwrap to EObject
        EObject unwrapped = NavigatorObjects.unwrapToEObject(element);
        if (unwrapped != null) {
            return extractProject(unwrapped);
        }

        Object project = NavigatorWrappers.read(element, NavigatorConstants.METHOD_GET_PROJECT);
        if (project instanceof IProject found) {
            return found;
        }
        Object model = NavigatorWrappers.read(element, NavigatorConstants.METHOD_GET_MODEL);
        return model instanceof EObject object ? extractProject(object) : null;
    }
}
