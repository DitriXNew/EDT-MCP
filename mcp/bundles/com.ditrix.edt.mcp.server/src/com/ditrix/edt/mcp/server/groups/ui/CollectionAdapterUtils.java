/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.groups.ui;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IAdaptable;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.ui.model.IWorkbenchAdapter;

/**
 * Utility class for working with Navigator collection adapters.
 * Uses MethodHandle for better performance than reflection.
 *
 * <p>This class caches MethodHandles for frequently used methods to avoid
 * repeated reflection lookups.</p>
 */
public final class CollectionAdapterUtils {
    // Package-visible so GroupNavigatorContentDeclarationTest checks the declared trigger against
    // the SAME class this matcher looks for, instead of a second literal that could drift from it.
    static final String COLLECTION_ADAPTER_CLASS_NAME =
        "com._1c.g5.v8.dt.navigator.adapters.CollectionNavigatorAdapterBase";

    private CollectionAdapterUtils() {
        // Utility class
    }

    /**
     * Checks if the element is a collection adapter.
     *
     * @param element the element to check
     * @return true if it's a collection adapter
     */
    public static boolean isCollectionAdapter(Object element) {
        if (element == null) {
            return false;
        }
        Class<?> clazz = element.getClass();
        while (clazz != null) {
            if (COLLECTION_ADAPTER_CLASS_NAME.equals(clazz.getName())) {
                return true;
            }
            clazz = clazz.getSuperclass();
        }
        return false;
    }

    /**
     * Gets the project from a navigator adapter.
     *
     * @param adapter the adapter
     * @return the project or null
     */
    public static IProject getProjectFromAdapter(Object adapter) {
        if (adapter instanceof IAdaptable adaptable) {
            return adaptable.getAdapter(IProject.class);
        }
        return null;
    }

    /**
     * Gets the model object name (collection type) from an adapter.
     * Uses cached MethodHandle for performance.
     *
     * @param adapter the adapter
     * @return the model object name or null
     */
    public static String getModelObjectName(Object adapter) {
        if (adapter == null) {
            return null;
        }

        // A successful MethodHandle invocation is authoritative even when it
        // returns null - only a missing handle or a failed invocation falls
        // through to the IWorkbenchAdapter fallback.
        CollectionAdapterMethods.HandleResult handleResult =
            CollectionAdapterMethods.invokeGetModelObjectName(adapter, adapter.getClass());
        if (handleResult.invoked) {
            return handleResult.value;
        }

        return getModelObjectNameFallback(adapter);
    }

    /**
     * Fallback model-object-name resolution via the IWorkbenchAdapter label
     * (spaces stripped), used when the getModelObjectName MethodHandle is
     * unavailable or fails.
     *
     * @param adapter the adapter
     * @return the label-derived name, or null
     */
    private static String getModelObjectNameFallback(Object adapter) {
        if (adapter instanceof IWorkbenchAdapter workbenchAdapter) {
            String label = workbenchAdapter.getLabel(adapter);
            if (label != null) {
                return label.replace(" ", "");
            }
        }
        return null;
    }

    /**
     * Gets the collection path for a collection adapter.
     * Only returns top-level collection types.
     * Returns null for nested collections.
     *
     * @param adapter the adapter
     * @return the collection path or null
     */
    public static String getCollectionPath(Object adapter) {
        String modelObjectName = getModelObjectName(adapter);
        if (modelObjectName == null) {
            return null;
        }

        // Check if this is a nested collection
        if (hasEObjectParent(adapter)) {
            return null;
        }

        return modelObjectName;
    }

    /**
     * Gets the full collection path including parent FQN for nested collections.
     *
     * @param adapter the adapter
     * @param parentFqnExtractor function to extract FQN from parent EObject
     * @return the full path or null
     */
    public static String getFullCollectionPath(Object adapter,
            java.util.function.Function<EObject, String> parentFqnExtractor) {
        String modelObjectName = getModelObjectName(adapter);
        if (modelObjectName == null) {
            return null;
        }

        EObject parentEObject = CollectionAdapterMethods.getParentEObject(adapter);
        if (parentEObject != null && parentFqnExtractor != null) {
            String parentFqn = parentFqnExtractor.apply(parentEObject);
            if (parentFqn != null) {
                return parentFqn + "." + modelObjectName;
            }
        }

        return modelObjectName;
    }

    /**
     * Checks if the adapter has an EObject parent (is a nested collection).
     */
    private static boolean hasEObjectParent(Object adapter) {
        return CollectionAdapterMethods.getParentEObject(adapter) != null;
    }

    /**
     * Clears the method caches. Useful for testing.
     */
    public static void clearCaches() {
        CollectionAdapterMethods.clearCaches();
    }
}
