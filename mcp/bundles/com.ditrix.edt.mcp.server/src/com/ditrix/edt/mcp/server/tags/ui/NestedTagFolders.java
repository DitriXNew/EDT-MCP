/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import java.util.Set;

import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.navigator.NavigatorObjects;

/** EDT nested object folders and their corresponding FQN prefixes. */
final class NestedTagFolders
{
    private final TagMatchIndex index;

    NestedTagFolders(TagMatchIndex index) {
        this.index = index;
    }

    /**
     * Checks if a nested object folder (Attributes, TabularSections, EnumValues, etc.)
     * contains any matching child elements.
     *
     * These folders have:
     * - getModel() or getModel(boolean) -> returns parent EObject (Document, Enum, etc.)
     * - getModelObjectName() -> returns "Attribute", "EnumValue", "TabularSection", etc.
     *
     * @param element the folder element
     * @return true if folder should be visible, false if not, null if not a nested folder
     */
    Boolean checkNestedObjectFolder(Object element) {
        try {
            // First get the parent EObject
            EObject parent = resolveNestedFolderParent(element);
            if (parent == null) {
                return null; // Not a nested folder // NOSONAR intentional tri-state Boolean; null is distinct from false for callers
            }

            // Get the parent's FQN
            String parentFqn = NavigatorObjects.extractFqn(parent);
            if (parentFqn == null) {
                return null; // NOSONAR intentional tri-state Boolean; null is distinct from false for callers
            }

            // Get the model object name (Attribute, EnumValue, TabularSection, etc.)
            String modelObjectName = resolveModelObjectName(element);
            if (modelObjectName == null) {
                return null; // NOSONAR intentional tri-state Boolean; null is distinct from false for callers
            }

            Set<String> projectFqns = index.getCurrentMatchingFqns();

            // Map folder model object names to FQN type prefixes
            // For example, "Attribute" in Document -> "DocumentAttribute"
            // "EnumValue" in Enum -> "EnumValue"
            String fqnTypePrefix = mapModelObjectNameToFqnType(parentFqn, modelObjectName);

            return matchesNestedFolderChild(projectFqns, parentFqn, modelObjectName, fqnTypePrefix);

        } catch (ReflectiveOperationException | SecurityException e) {
            NavigatorObjects.logReflectionFailureOnce(element, "nestedFolder", e);
            return null; // NOSONAR intentional tri-state Boolean; null is distinct from false for callers
        }
    }

    /**
     * Resolves the parent {@link EObject} of a nested object folder via reflection: tries
     * {@code getModel(boolean)} then {@code getModel()}. Returns the parent EObject, or
     * {@code null} when neither accessor yields an EObject. Side-effect free; non-
     * {@link NoSuchMethodException} reflection failures propagate to the caller (preserving
     * the original outer try/catch behaviour).
     */
    private static EObject resolveNestedFolderParent(Object element) throws ReflectiveOperationException {
        // Try getModel() or getModel(false)
        for (String methodName : new String[]{"getModel"}) {
            try {
                // Try getModel(boolean)
                var method = element.getClass().getMethod(methodName, boolean.class);
                Object result = method.invoke(element, false);
                if (result instanceof EObject eObj) {
                    return eObj;
                }
            } catch (NoSuchMethodException e) {
                // Try without parameter
                try {
                    var method = element.getClass().getMethod(methodName);
                    Object result = method.invoke(element);
                    if (result instanceof EObject eObj) {
                        return eObj;
                    }
                } catch (NoSuchMethodException e2) {
                    // Ignore
                }
            }
        }
        return null;
    }

    /**
     * Reads the folder's model object name (Attribute, EnumValue, TabularSection, etc.) via the
     * reflective {@code getModelObjectName()} accessor. Returns the name, or {@code null} when the
     * accessor is absent or yields null. Side-effect free; non-{@link NoSuchMethodException}
     * reflection failures propagate to the caller (preserving the original outer try/catch).
     */
    private static String resolveModelObjectName(Object element) throws ReflectiveOperationException {
        try {
            var method = element.getClass().getMethod("getModelObjectName");
            Object result = method.invoke(element);
            if (result != null) {
                return result.toString();
            }
        } catch (NoSuchMethodException e) {
            // Ignore
        }
        return null;
    }

    /**
     * Decides whether any matching FQN is a child of the nested folder. With a known
     * {@code fqnTypePrefix}, a child is {@code parentFqn.fqnTypePrefix.*}; without a mapping, it
     * falls back to any FQN that contains {@code .modelObjectName.} and starts with {@code parentFqn.}.
     * Pure computation over the supplied FQN set.
     */
    private static boolean matchesNestedFolderChild(Set<String> projectFqns, String parentFqn,
        String modelObjectName, String fqnTypePrefix) {
        if (fqnTypePrefix == null) {
            // No mapping, fall back to checking if any matching FQN contains this segment
            for (String fqn : projectFqns) {
                if (fqn.contains("." + modelObjectName + ".") && fqn.startsWith(parentFqn + ".")) {
                    return true;
                }
            }
            return false;
        }

        // Check if any matching FQN is a child of parent.FqnType.*
        String searchPrefix = parentFqn + "." + fqnTypePrefix + ".";
        for (String fqn : projectFqns) {
            if (fqn.startsWith(searchPrefix)) {
                return true;
            }
        }

        return false;
    }

    /**
     * Maps a model object name (from getModelObjectName) to the FQN type prefix.
     * For example:
     * - "Attribute" in Document -> "DocumentAttribute"
     * - "EnumValue" in Enum -> "EnumValue"
     * - "Dimension" in InformationRegister -> "InformationRegisterDimension"
     */
    private String mapModelObjectNameToFqnType(String parentFqn, String modelObjectName) {
        // Get the parent type (first segment)
        String[] parts = parentFqn.split("\\.");
        if (parts.length < 1) {
            return null;
        }
        String parentType = parts[0];

        // Enum values have their own FQN type. Other nested types use the parent prefix.
        return "EnumValue".equals(modelObjectName) ? "EnumValue" : parentType + modelObjectName;

    }
}
