/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;

import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange;
import com.ditrix.edt.mcp.server.utils.TemplateContentSupport;
import com.ditrix.edt.mcp.server.utils.TypeChangeDefaults;

/** Per-call write facts. Only the detached export addresses and report data leave the transaction. */
final class PropertyWriteOutcome
{
    static final String KEY_APPLIED = "applied"; //$NON-NLS-1$

    /** Output result key: whether the change was exported to disk. */
    static final String KEY_PERSISTED = "persisted"; //$NON-NLS-1$

    /** Output value for the action: the node was modified. */
    static final String VAL_MODIFIED = "modified"; //$NON-NLS-1$

    String fileOwnerFqn;
    String contentFqn;
    TypeChangeDefaults.Reset typeReset = TypeChangeDefaults.Reset.NONE;
    final LocalizedWriteReport localizedReport = new LocalizedWriteReport();
    final List<String> cascadedPackageNames = new ArrayList<>();
    final List<String> cascadedExportFqns = new ArrayList<>();

    void retypeTemplate(EObject applyTo, TemplateType requestedTemplateType,
        TemplateContentSupport.Context templates, IBmTransaction tx, String normFqn)
    {
        if (applyTo instanceof BasicTemplate && requestedTemplateType != null)
        {
            AdoptedPropertyRouter.requireStillWritten(applyTo,
                MdClassPackage.Literals.BASIC_TEMPLATE__TEMPLATE_TYPE, null, normFqn);
            contentFqn = templates.retype((BasicTemplate)applyTo, requestedTemplateType, tx);
        }
    }

    List<String> exportFqns(List<PreparedChange> changes)
    {
        // Keep the owner first, followed by content, affected siblings and external objects
        // written by individual properties (e.g. a ScheduledJob's schedule).
        Set<String> exports = new LinkedHashSet<>();
        exports.add(fileOwnerFqn);
        if (contentFqn != null) exports.add(contentFqn);
        exports.addAll(cascadedExportFqns);
        for (PreparedChange change : changes)
        {
            String written = change.exportFqn();
            if (written != null) exports.add(written);
        }
        return new ArrayList<>(exports);
    }
}
