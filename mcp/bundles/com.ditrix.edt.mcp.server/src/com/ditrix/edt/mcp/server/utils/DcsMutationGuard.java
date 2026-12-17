/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;

/** Safety checks shared by destructive DCS mutations. */
public final class DcsMutationGuard
{
    private DcsMutationGuard()
    {
        // Utility class
    }

    /** Checks the attached model before commit, independently of the serializer's XML projection. */
    public static String xmlReplaceError(DataCompositionSchema requested, DataCompositionSchema actual,
        DcsAddress target)
    {
        var expectedCounts = DcsReadProjection.schemaCounts(requested);
        var actualCounts = DcsReadProjection.schemaCounts(actual);
        String difference = DcsModelComparison.firstDifference(requested, actual);
        if (difference == null && expectedCounts.equals(actualCounts)) return null;
        return "XML replacement was refused at '" + target + "' because the attached EDT model " //$NON-NLS-1$ //$NON-NLS-2$
            + "differs from the parsed schema: " + (difference == null ? "collection counts" : difference) //$NON-NLS-1$ //$NON-NLS-2$
            + ". Requested: " + expectedCounts //$NON-NLS-1$
            + "; model: " + actualCounts + ". Re-open or clean the project, run dcs action='get', " //$NON-NLS-1$ //$NON-NLS-2$
            + "then retry the complete XML replacement; nothing was written."; //$NON-NLS-1$
    }

    /** Refuses authoritative replacement when it would discard an unmodellable descendant. */
    public static String replaceError(EObject root, DcsAddress target,
        DcsWriterCatalogues catalogues)
    {
        if (root == null || target == null) return null;
        DcsReadPointers.ReplacementScope scope = DcsReadPointers.replacementScope(root, target);
        String targetAddress = scope.address();
        ReplacementBlockers blockers = new ReplacementBlockers();
        for (DcsReadProjection.Unmodellable node :
            DcsReadProjection.unmodellableNodes(root, target.rootFqn(), catalogues, scope.outsideScope()))
        {
            String address = node.address();
            if (!target.hasPointer() || address.equals(targetAddress)
                || address.startsWith(targetAddress + "/")) //$NON-NLS-1$
            {
                blockers.add(node, address);
            }
        }
        return blockers.error(target, catalogues);
    }

    private static final class ReplacementBlockers
    {
        private final List<String> blocked = new ArrayList<>();
        private String deliberateRefusal = null;
        private boolean parameterRefusal = false;
        private boolean templateRefusal = false;

        void add(DcsReadProjection.Unmodellable node, String address)
        {
            blocked.add(node + " (" + node.reason() + ")"); //$NON-NLS-1$ //$NON-NLS-2$
            parameterRefusal |= "SettingsParameterValue".equals(node.className()) //$NON-NLS-1$
                || "DataCompositionParameterValue".equals(node.className()); //$NON-NLS-1$
            templateRefusal |= "DataCompositionSchemaTemplateDescription".equals(node.className()) //$NON-NLS-1$
                || "DataCompositionSchemaGroupTemplate".equals(node.className()); //$NON-NLS-1$
            if (deliberateRefusal == null)
            {
                deliberateRefusal = DcsUnsupportedAuthoring.refusal(node.className(), address);
            }
        }

        String error(DcsAddress target, DcsWriterCatalogues catalogues)
        {
            if (blocked.isEmpty()) return null;
            if (deliberateRefusal != null) return deliberateRefusal;
            return "action='replace' refuses target '" + target //$NON-NLS-1$
                + "' because it contains content this writer cannot model: " //$NON-NLS-1$
                + String.join(", ", blocked) //$NON-NLS-1$
                + wayOut(catalogues);
        }

        /** How the refusal ends: the way out of a parameter or a template refusal, or the general one. */
        private String wayOut(DcsWriterCatalogues catalogues)
        {
            if (parameterRefusal)
            {
                return parameterWayOut(catalogues != null && catalogues.isSchemaRoot());
            }
            if (templateRefusal)
            {
                return TEMPLATE_WAY_OUT;
            }
            return ". Remove or relocate those nodes in the DCS designer, or replace a narrower " //$NON-NLS-1$
                + "fully modelled node."; //$NON-NLS-1$
        }

        /**
         * The way out of a parameter-value refusal. The lossless XML channel replaces a bare
         * DataCompositionSchema root only, so it is named only when the scanned root is a schema; a
         * form's conditional appearance and a dynamic list have no such channel.
         */
        private static String parameterWayOut(boolean schemaRoot)
        {
            return ". Use action='update' on those items \u2014 it keeps every member the body does not name" //$NON-NLS-1$
                + (schemaRoot
                    ? " \u2014 or carry the whole schema through the lossless XML channel (action='replace', " //$NON-NLS-1$
                        + "type='schema', body={xml:...} on the bare schema root)" //$NON-NLS-1$
                    : "") //$NON-NLS-1$
                + "; otherwise remove or relocate those nodes in the DCS designer, or replace a narrower " //$NON-NLS-1$
                + "fully modelled node."; //$NON-NLS-1$
        }
    }

    /** The way out of a template refusal: a patch that keeps the stored value, or the XML channel. */
    private static final String TEMPLATE_WAY_OUT = ". Nothing was written. Patch single cells of " //$NON-NLS-1$
        + "that template with action='update' and body.cells (it keeps every stored value it does not " //$NON-NLS-1$
        + "name), or carry the whole schema through the lossless XML channel (action='replace', " //$NON-NLS-1$
        + "type='schema', body={xml:...} on the bare schema root)."; //$NON-NLS-1$

    /** Refuses identity removal/rename while canonical referring nodes still exist. */
    public static String referenceError(EObject root, DcsAddress target, String kind,
        String identity)
    {
        String rootAddress = target == null ? null : target.rootFqn();
        return referenceError(root, rootAddress, target, kind, identity);
    }

    /** Refuses identity removal/rename within a subtree rooted at a canonical DCS address. */
    public static String referenceError(EObject root, String rootAddress, DcsAddress target,
        String kind, String identity)
    {
        if (root == null || rootAddress == null || target == null) return null;
        List<String> references = DcsReadProjection.referenceAddressesAt(root, rootAddress, kind,
            identity);
        String targetAddress = target.toString();
        references.removeIf(address -> address.equals(targetAddress)
            || address.startsWith(targetAddress + "/")); //$NON-NLS-1$
        if (references.isEmpty()) return null;
        return "Cannot remove or rename " + kind + " '" + identity + "' at '" + target //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "' because these nodes still refer to it: " + String.join(", ", references) //$NON-NLS-1$ //$NON-NLS-2$
            + ". Update or remove those referring nodes first, re-run get, then retry with its new hash."; //$NON-NLS-1$
    }
}
