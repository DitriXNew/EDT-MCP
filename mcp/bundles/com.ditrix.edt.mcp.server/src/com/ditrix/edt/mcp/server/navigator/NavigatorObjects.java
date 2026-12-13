/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.navigator;

import java.lang.reflect.Method;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;

/**
 * Shared object access for Navigator filters, actions and refactoring contributors.
 * Consolidates duplicate code for FQN extraction, project resolution, and reflection.
 *
 * <p>This class uses reflection to access metadata object properties because:
 * <ul>
 *   <li>Avoids compile-time dependencies on internal EDT metadata model classes</li>
 *   <li>Provides better plugin compatibility across EDT versions</li>
 *   <li>Handles various object types uniformly</li>
 * </ul>
 * </p>
 */
public final class NavigatorObjects {
    /** Reports each failing optional accessor once, preserving target Errors. */
    public static void logReflectionFailureOnce(Object target, String method, Exception failure) {
        NavigatorWrappers.logReflectionFailureOnce(target, method, failure);
    }

    private NavigatorObjects() {
        // Utility class
    }

    // ===== FQN Extraction =====

    /**
     * Extracts the fully qualified name (FQN) from a metadata object.
     *
     * <p>The FQN is built by traversing the containment hierarchy upwards,
     * combining type names and object names. For example:
     * <ul>
     *   <li>"Document.SalesOrder" - top-level document</li>
     *   <li>"Catalog.Products.Attribute.Name" - nested attribute</li>
     *   <li>"Subsystem.Sales.Subsystem.Orders" - nested subsystem</li>
     * </ul>
     * </p>
     *
     * <p>Special handling is applied for Subsystems to use getParentSubsystem()
     * instead of eContainer() for proper nested subsystem FQN building.</p>
     *
     * @param mdObject the metadata EObject (can be null)
     * @return the FQN string or null if extraction fails
     */
    public static String extractFqn(EObject mdObject) {
        if (mdObject == null) {
            return null;
        }

        try {
            StringBuilder fqnBuilder = new StringBuilder();
            EObject current = mdObject;

            while (current != null) {
                // Stop at Configuration root or internal model objects
                if (current instanceof Configuration || current.eClass().getName().startsWith("Md")) {
                    break;
                }

                appendSegment(fqnBuilder, current);
                current = getParentForFqn(current);
            }

            return fqnBuilder.length() > 0 ? fqnBuilder.toString() : null;

        } catch (Exception e) {
            Log.debug("Failed to extract FQN from " + mdObject.eClass().getName());
            return null;
        }
    }

    private static void appendSegment(StringBuilder fqnBuilder, EObject current) {
        String typeName = current.eClass().getName();
        String name = getObjectName(current);

        if (name != null && !name.isEmpty()) {
            String part = typeName + "." + name;
            if (fqnBuilder.length() > 0) {
                fqnBuilder.insert(0, ".");
            }
            fqnBuilder.insert(0, part);
        }
    }

    /**
     * Extracts the FQN from a BM object, with fallback to manual extraction.
     *
     * @param bmObject the BM object
     * @return the FQN string or null
     */
    public static String extractFqn(IBmObject bmObject) {
        if (bmObject == null) {
            return null;
        }

        try {
            String fqn = bmObject.bmGetFqn();
            if (fqn != null && !fqn.isEmpty()) {
                return fqn;
            }
        } catch (Exception e) {
            // Fallback to manual extraction
        }

        return extractFqn((EObject) bmObject);
    }

    /**
     * Gets the parent object for FQN building.
     *
     * <p>Special handling for Subsystem: uses getParentSubsystem() to correctly
     * handle nested subsystems, which are not contained via eContainer().</p>
     *
     * @param eObject the current object
     * @return the parent object to use for FQN building, or null if at root
     */
    public static EObject getParentForFqn(EObject eObject) {
        if (eObject == null) {
            return null;
        }

        // Special handling for Subsystem - use getParentSubsystem() for nested subsystems
        if (eObject instanceof Subsystem subsystem) {
            Subsystem parentSubsystem = subsystem.getParentSubsystem();
            if (parentSubsystem != null) {
                return parentSubsystem;
            }
            // If no parent subsystem, fall through to eContainer
        }

        // Default: use eContainer for other types
        return eObject.eContainer();
    }

    /**
     * Gets the name of a metadata object.
     *
     * <p>For MdObject instances, uses the getName() method directly.
     * Falls back to reflection for other types.</p>
     *
     * @param eObject the object
     * @return the name string or null if not found
     */
    public static String getObjectName(EObject eObject) {
        if (eObject == null) {
            return null;
        }

        // Use MdObject interface directly if available
        if (eObject instanceof MdObject mdObject) {
            return mdObject.getName();
        }

        // Fallback to reflection for other types
        try {
            for (Method m : eObject.getClass().getMethods()) {
                if ("getName".equals(m.getName())
                        && m.getParameterCount() == 0) {
                    Object name = m.invoke(eObject);
                    return name != null ? name.toString() : null;
                }
            }
        } catch (Exception e) {
            Log.debug("Failed to get name from " + eObject.eClass().getName());
        }
        return null;
    }

    // ===== Project Extraction =====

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
    public static IProject extractProject(EObject eObject) {
        return NavigatorProjects.extractProject(eObject);
    }

    /**
     * Extracts the project from any element type.
     * Handles IProject, EObject, and wrapper objects.
     *
     * @param element the element (IProject, EObject, or wrapper)
     * @return the project or null
     */
    public static IProject extractProjectFromElement(Object element) {
        return NavigatorProjects.extractProjectFromElement(element);
    }

    /**
     * Attempts to unwrap a wrapper object to find an EObject inside.
     *
     * <p>This handles various navigator wrapper classes by trying common
     * getter methods: getTarget(), getData(), getElement(), getValue(), getObject(), getModel().</p>
     *
     * @param element the wrapper element
     * @return the unwrapped EObject or null
     */
    public static EObject unwrapToEObject(Object element) {
        if (element == null) {
            return null;
        }

        if (element instanceof EObject eObject) {
            return eObject;
        }

        String[] methodNames = {"getTarget", "getData", "getElement", "getValue", "getObject", "getModel"};

        for (String methodName : methodNames) {
            Object result = NavigatorWrappers.read(element, methodName);
            EObject nested = unwrapToEObject(result);
            if (nested != null) {
                return nested;
            }
        }
        return null;
    }

    /**
     * Extracts a metadata object from a selection element.
     * Objects in EDT navigator tree are directly EObjects (MdObject instances).
     *
     * @param element the selection element
     * @return the EObject or null
     */
    public static EObject extractMdObject(Object element) {
        if (element == null) {
            return null;
        }

        // Objects in EDT navigator are directly EObjects
        if (element instanceof EObject eobj) {
            return eobj;
        }

        // Try Platform adapter as fallback
        try {
            Object adapted = org.eclipse.core.runtime.Platform.getAdapterManager()
                .getAdapter(element, EObject.class);
            if (adapted instanceof EObject eobj) {
                return eobj;
            }
        } catch (Exception e) {
            Log.debug("Failed to adapt element to EObject");
        }

        return null;
    }
}
