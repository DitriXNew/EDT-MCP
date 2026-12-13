/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.navigator;

/** Parts of a stored Navigator address and its leaf rename. */
public final class NavigatorFqn
{
    private NavigatorFqn() { }

    /**
     * Builds a new FQN by replacing the last name component with a new name.
     * Used during rename refactoring.
     *
     * @param oldFqn the old FQN (e.g., "Document.OldName")
     * @param newName the new name (e.g., "NewName")
     * @return the new FQN (e.g., "Document.NewName") or null if invalid input
     */
    public static String buildNewFqn(String oldFqn, String newName) {
        if (oldFqn == null || newName == null) {
            return null;
        }

        // FQN format: Type.Name or Type.Name.Type.Name...
        // We need to replace the last Name with newName
        int lastDot = oldFqn.lastIndexOf('.');
        if (lastDot > 0) {
            return oldFqn.substring(0, lastDot + 1) + newName;
        }

        return newName;
    }

    /**
     * Checks if an FQN starts with the given type prefix.
     *
     * @param fqn the FQN to check
     * @param type the type prefix (e.g., "Document", "Catalog")
     * @return true if FQN starts with type + "."
     */
    public static boolean isFqnOfType(String fqn, String type) {
        if (fqn == null || type == null) {
            return false;
        }
        return fqn.startsWith(type + ".");
    }

    /**
     * Gets the top-level type from an FQN.
     *
     * @param fqn the FQN (e.g., "Document.SalesOrder.Attribute.Name")
     * @return the type (e.g., "Document") or null
     */
    public static String getTypeFromFqn(String fqn) {
        if (fqn == null || fqn.isEmpty()) {
            return null;
        }
        int dot = fqn.indexOf('.');
        return dot > 0 ? fqn.substring(0, dot) : null;
    }

    /**
     * Gets the top-level object name from an FQN.
     *
     * @param fqn the FQN (e.g., "Document.SalesOrder.Attribute.Name")
     * @return the object name (e.g., "SalesOrder") or null
     */
    public static String getTopNameFromFqn(String fqn) {
        if (fqn == null || fqn.isEmpty()) {
            return null;
        }
        String[] parts = fqn.split("\\.");
        return parts.length >= 2 ? parts[1] : null;
    }
}
