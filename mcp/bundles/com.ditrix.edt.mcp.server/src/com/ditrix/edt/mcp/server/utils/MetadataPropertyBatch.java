// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PrepareContext;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.TypeBuilder;
import com.google.gson.JsonObject;

/** Validates the property batch, applies final types and then writes dependent values. */
final class MetadataPropertyBatch
{
    private MetadataPropertyBatch()
    {
    }

    static TypeChangeDefaults.Reset applyChanges(EObject target, List<PreparedChange> changes,
        IBmTransaction tx, String fqn)
    {
        for (PreparedChange change : changes)
        {
            if (!MetadataTypeChanges.isRoutedWrite(change))
            {
                AdoptedPropertyRouter.requireStillWritten(target, change.feature(), change.bindingFeature(), fqn);
            }
        }
        TypeChangeDefaults.Reset reset = applyTypeChanges(target, changes, tx);
        for (PreparedChange change : changes)
        {
            // The complete batch was checked above; templateType was initialized by the caller.
            if (!change.isTypeChange()
                && change.feature() != MdClassPackage.Literals.BASIC_TEMPLATE__TEMPLATE_TYPE)
            {
                change.applyTo(target, tx);
            }
        }
        return reset;
    }

    /** Check the batch before writing, then apply only the last type change for each feature. */
    private static TypeChangeDefaults.Reset applyTypeChanges(EObject target, List<PreparedChange> changes,
        IBmTransaction tx)
    {
        Map<EStructuralFeature, PreparedChange> lastTypeWrites = new LinkedHashMap<>();
        for (PreparedChange change : changes)
        {
            if (change.isTypeChange())
            {
                lastTypeWrites.put(change.feature(), change);
            }
        }
        String valueError = MetadataBatchValidation.memberValueTypeError(target, changes);
        if (valueError != null) throw new IllegalArgumentException(valueError);
        TypeChangeDefaults.Reset reset = TypeChangeDefaults.Reset.NONE;
        for (PreparedChange change : lastTypeWrites.values())
        {
            TypeChangeDefaults.Reset applied = change.applyTo(target, tx);
            if (applied != TypeChangeDefaults.Reset.NONE)
            {
                reset = applied;
            }
        }
        return reset;
    }

    static String validateAndPrepare(IProject project, MetadataScope scope, Configuration config,
        Version version, MdObject target, List<JsonObject> properties, List<PreparedChange> changes,
        MdNameNormalizer.Report normReport, boolean isExtensionProject, TypeBuilder typeBuilder)
    {
        // A field list is judged on the object as it stands; a property in the same batch that changes
        // whether EDT offers a standard field the list names (a length, hierarchical, owners, ...) would
        // change that state under the entry (issue #740).
        String batchErr = MetadataBatchValidation.fieldListBatchError(target, properties);
        if (batchErr != null)
        {
            return batchErr;
        }
        PrepareContext ctx = new PrepareContext(project, scope, config, version,
            MetadataBatchValidation.declaredCodesAfterBatch(config, target, properties),
            MetadataTypeBuilder.TypeTarget.METADATA, typeBuilder);
        for (JsonObject prop : properties)
        {
            // The mdclass path has no <extInfo> (extInfo == null): findFeature then classifies only the
            // object's own features, so this stays byte-identical to the pre-extInfo behaviour.
            String pErr = MetadataPropertyPreparation.prepare(ctx, target, null, prop, changes, normReport,
                isExtensionProject);
            if (pErr != null)
            {
                return pErr;
            }
        }
        String valueError = MetadataBatchValidation.memberValueTypeError(target, changes);
        return valueError == null ? null : ToolResult.error(valueError).toJson();
    }
}
