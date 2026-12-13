/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import java.util.Set;

import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.navigator.NavigatorObjects;

/** FQN tests for top-level metadata folders and unwrapped Navigator elements. */
final class TagMetadataFolders
{
    /**
     * Common metadata type names that appear in the "Common" folder.
     * These are the types that don't have their own top-level folder in navigator.
     * IMPORTANT: Must be declared BEFORE COMMON_METADATA_TYPES to avoid null during static init.
     */
    private static final Set<String> COMMON_TYPE_NAMES = Set.of(
        "Subsystem", "CommonModule", "SessionParameter", "Role", "CommonAttribute",
        "ExchangePlan", "FilterCriterion", "EventSubscription", "ScheduledJob", "Bot",
        "FunctionalOption", "FunctionalOptionsParameter", "DefinedType", "SettingsStorage",
        "CommonForm", "CommonCommand", "CommandGroup", "CommonTemplate", "CommonPicture",
        "XDTOPackage", "WebService", "HTTPService", "WSReference", "WebSocketClient",
        "IntegrationService", "Style", "StyleItem", "PaletteColor", "Language"
    );

    /**
     * Set of metadata types that appear under "Common" folder in the navigator.
     * Derived dynamically from MdClassPackage using reflection.
     */
    private static final Set<String> COMMON_METADATA_TYPES = initCommonMetadataTypes();

    /**
     * Initializes the set of common metadata types from MdClassPackage.
     * Uses reflection to get all EClass types and filters by known common type names.
     * This ensures we use the actual EMF type names.
     */
    private static Set<String> initCommonMetadataTypes() {
        Set<String> result = new java.util.HashSet<>();
        org.eclipse.emf.ecore.EPackage pkg =
            com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage.eINSTANCE;

        for (org.eclipse.emf.ecore.EClassifier classifier : pkg.getEClassifiers()) {
            if (classifier instanceof org.eclipse.emf.ecore.EClass eClass) {
                String name = eClass.getName();
                if (COMMON_TYPE_NAMES.contains(name)) {
                    result.add(name);
                }
            }
        }

        // Fallback to hardcoded names if reflection failed
        if (result.isEmpty()) {
            return COMMON_TYPE_NAMES;
        }

        return result;
    }

    /**
     * Decides visibility for a non-{@link EObject} navigator element by inspecting its class name:
     * the "Common" folder, navigator folder containers (nested-object or top-level type folders), and
     * a final attempt to unwrap an underlying EObject. Unknown elements are hidden.
     *
     * @param element the navigator element to test
     * @return true if the element should be visible
     */
    boolean selectByElementClass(Object element) {
        // Check if this is a Navigator folder (e.g., DocumentNavigatorAdapter$Folder)
        String className = element.getClass().getName();

        // Handle CommonNavigatorAdapter - it's the "Common" folder containing subsystems, common modules, etc.
        if (className.endsWith("CommonNavigatorAdapter")) {
            // Check if any matching FQN belongs to a "common" metadata type
            return hasMatchingFqnsForAnyType(COMMON_METADATA_TYPES);
        }

        // Handle navigator folder containers - fix operator precedence
        if (className.contains("NavigatorAdapter$Folder") ||
                (className.contains("NavigatorAdapter") && !className.endsWith("CommonNavigatorAdapter"))) {
            // First, try to handle as a nested object folder (Attributes, TabularSections, etc.)
            // These folders have a parent EObject and a model object name
            Boolean nestedResult = nested.checkNestedObjectFolder(element);
            if (nestedResult != null) {
                return nestedResult;
            }

            // Fall back to type-based check for top-level folders
            String metadataType = extractMetadataTypeFromFolderClass(className);
            if (metadataType != null) {
                return hasMatchingFqnsForType(metadataType);
            }
        }

        // Try to unwrap CommonNavigatorAdapter or similar
        EObject unwrapped = NavigatorObjects.unwrapToEObject(element);
        if (unwrapped != null) {
            String fqn = NavigatorObjects.extractFqn(unwrapped);
            if (fqn != null) {
                return matchesFqnOrParent(fqn);
            }
        }

        // IMPORTANT: Unknown elements should NOT be visible by default during tag search!
        // Only show elements we explicitly matched
        return false;
    }

    /**
     * Checks if FQN matches directly or is a parent of a matching FQN.
     * Uses currentFilterProject context.
     */
    private boolean matchesFqnOrParent(String fqn) {
        Set<String> projectFqns = index.getCurrentMatchingFqns();

        // Direct match
        if (projectFqns.contains(fqn)) {
            return true;
        }

        // Check if this is a parent of any matching FQN
        String prefix = fqn + ".";
        for (String matchingFqn : projectFqns) {
            if (matchingFqn.startsWith(prefix)) {
                return true;
            }
        }

        // Check if this FQN is part of a matching FQN path
        // (to show intermediate nodes in the tree)
        for (String matchingFqn : projectFqns) {
            if (matchingFqn.startsWith(fqn)) {
                // This element is on the path to a matching element
                return true;
            }
        }

        return false;
    }

    /**
     * Extracts metadata type from Navigator folder class name.
     * E.g., "DocumentNavigatorAdapter$Folder" -> "Document"
     * Uses ALL_METADATA_TYPES list built dynamically from MdClassPackage.
     */
    private String extractMetadataTypeFromFolderClass(String className) {
        // Format: com._1c.g5.v8.dt.md.ui.navigator.adapters.XXXNavigatorAdapter$Folder
        // or com._1c.g5.v8.dt.md.ui.navigator.adapters.XXXNavigatorAdapter

        // Get all metadata type names from MdClassPackage via reflection
        // Check in order from longest to shortest to handle cases like
        // "InformationRegisterNavigatorAdapter" vs "RegisterNavigatorAdapter"
        return ALL_METADATA_TYPES.stream()
            .filter(typeName -> className.contains(typeName + "NavigatorAdapter"))
            .findFirst()
            .orElse(null);
    }

    /**
     * All metadata types from MdClassPackage.
     * Sorted by length descending to match longer names first.
     */
    private static final java.util.List<String> ALL_METADATA_TYPES = initAllMetadataTypes();

    /**
     * Initializes list of all metadata types from MdClassPackage using reflection.
     * Gets all EClass types from the package and sorts by length descending.
     */
    private static java.util.List<String> initAllMetadataTypes() {
        java.util.List<String> types = new java.util.ArrayList<>();
        org.eclipse.emf.ecore.EPackage pkg =
            com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage.eINSTANCE;

        for (org.eclipse.emf.ecore.EClassifier classifier : pkg.getEClassifiers()) {
            if (classifier instanceof org.eclipse.emf.ecore.EClass eClass) {
                // Only include concrete metadata types (not abstract)
                if (!eClass.isAbstract() && !eClass.isInterface()) {
                    types.add(eClass.getName());
                }
            }
        }

        // Sort by length descending so longer names match first
        types.sort((a, b) -> b.length() - a.length());
        return types;
    }

    /**
     * Checks if any matching FQN starts with the given metadata type.
     * Uses currentFilterProject context.
     */
    private boolean hasMatchingFqnsForType(String metadataType) {
        Set<String> projectFqns = index.getCurrentMatchingFqns();
        String prefix = metadataType + ".";
        for (String fqn : projectFqns) {
            if (fqn.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks if any matching FQN starts with any of the given metadata types.
     * Uses currentFilterProject context.
     *
     * @param metadataTypes set of metadata type names to check
     * @return true if any matching FQN belongs to one of the specified types
     */
    private boolean hasMatchingFqnsForAnyType(Set<String> metadataTypes) {
        Set<String> projectFqns = index.getCurrentMatchingFqns();
        for (String fqn : projectFqns) {
            int dotIndex = fqn.indexOf('.');
            if (dotIndex > 0) {
                String type = fqn.substring(0, dotIndex);
                if (metadataTypes.contains(type)) {
                    return true;
                }
            }
        }
        return false;
    }

    private final TagMatchIndex index;
    private final NestedTagFolders nested;

    TagMetadataFolders(TagMatchIndex index) {
        this.index = index;
        this.nested = new NestedTagFolders(index);
    }
}
