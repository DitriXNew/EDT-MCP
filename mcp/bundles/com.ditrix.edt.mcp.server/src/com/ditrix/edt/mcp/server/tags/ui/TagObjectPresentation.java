/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import org.eclipse.core.resources.IProject;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.widgets.Display;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com._1c.g5.v8.dt.md.ui.shared.MdUiSharedImages;

/** Navigation, label and icon for a metadata object in the tag view. */
final class TagObjectPresentation
{
    private TagObjectPresentation() { }

    /**
     * Navigate to a metadata object in EDT navigator.
     * Uses EDT's BM model to find and open the object by FQN dynamically.
     * This approach works for all metadata types without hardcoding.
     *
     * @param project the project containing the object
     * @param fqn the fully qualified name of the object
     */
    static void navigateToObject(IProject project, String fqn) {
        if (project == null || fqn == null) {
            return;
        }

        try {
            // Use BmModelManager to get object by FQN dynamically
            com._1c.g5.v8.dt.core.platform.IBmModelManager bmModelManager =
                EdtAccess.projects().getBmModelManager();

            if (bmModelManager == null) {
                Log.error("BmModelManager not available", null);
                return;
            }

            com._1c.g5.v8.bm.integration.IBmModel bmModel = BmModelResolver.resolve(project, bmModelManager).getModel();
            if (bmModel == null) {
                Log.error("BM model not found for project: " + project.getName(), null);
                return;
            }

            // Execute readonly task to get object by FQN
            final String targetFqn = fqn;
            org.eclipse.emf.ecore.EObject targetObject = (org.eclipse.emf.ecore.EObject)
                com.ditrix.edt.mcp.server.utils.BmTransactions.<com._1c.g5.v8.bm.core.IBmObject>read(
                    bmModel, "Get object by FQN",
                    (transaction, progressMonitor) -> transaction.getTopObjectByFqn(targetFqn));

            if (targetObject != null) {
                // Open in editor using EDT's OpenHelper
                Display.getDefault().asyncExec(() -> {
                    try {
                        com._1c.g5.v8.dt.ui.util.OpenHelper openHelper =
                            new com._1c.g5.v8.dt.ui.util.OpenHelper();
                        openHelper.openEditor(targetObject);
                    } catch (Exception e) {
                        Log.error("Failed to open object: " + fqn, e);
                    }
                });
            } else {
                Log.info("Object not found by FQN: " + fqn);
            }
        } catch (Exception e) {
            Log.error("Failed to navigate to object: " + fqn, e);
        }
    }

    /**
     * Simplify FQN for display by removing intermediate type names.
     * Example: "InformationRegister.ItemSegments.InformationRegisterDimension.Segment"
     *       -> "InformationRegister.ItemSegments.Segment"
     *
     * FQN pattern is always: Type1.Name1.Type2.Name2.Type3.Name3...
     * We keep: Type1.Name1.Name2.Name3...
     */
    static String simplifyFqn(String fqn) {
        if (fqn == null || fqn.isEmpty()) {
            return fqn;
        }

        String[] parts = fqn.split("\\.");
        if (parts.length <= 2) {
            // Simple case: "Document.SalesOrder" - already simplified
            return fqn;
        }

        StringBuilder sb = new StringBuilder();
        sb.append(parts[0]); // Type1 (e.g., "InformationRegister")

        // Add all name parts (odd indices): Name1, Name2, Name3...
        for (int i = 1; i < parts.length; i += 2) {
            sb.append(".").append(parts[i]);
        }

        return sb.toString();
    }

    /**
     * Get icon for a metadata object by FQN.
     * Uses EDT's standard icons from MdUiSharedImages.getMdClassImage(EClass).
     * Extracts the type name from FQN and gets EClass from MdClassPackage.
     */
    static Image getObjectIcon(String fqn) {
        if (fqn == null || !fqn.contains(".")) {
            return null;
        }

        String[] parts = fqn.split("\\.");

        // FQN pattern: Type1.Name1.Type2.Name2...
        // Types are at even indices (0, 2, 4...)
        // For nested objects, use the last type (at parts.length - 2)
        String typeName = parts[0]; // default to first type
        if (parts.length >= 4) {
            typeName = parts[parts.length - 2];
        }

        try {
            // Get EClass from MdClassPackage by type name
            org.eclipse.emf.ecore.EClassifier classifier =
                com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage.eINSTANCE.getEClassifier(typeName);

            if (classifier instanceof org.eclipse.emf.ecore.EClass eClass) {
                return MdUiSharedImages.getMdClassImage(eClass);
            }
        } catch (Exception e) {
            // Fallback to null if EClass not found
        }

        return null;
    }
}
