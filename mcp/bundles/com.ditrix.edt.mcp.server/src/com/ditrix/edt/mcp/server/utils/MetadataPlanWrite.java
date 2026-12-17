// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.form.model.FormAttribute;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange;

/** Applies prepared form and metadata plans to a transaction-local target. */
final class MetadataPlanWrite
{
    private MetadataPlanWrite()
    {
    }

    static TypeChangeDefaults.Reset applyFormDataPath(PreparedChange change, EObject target,
        IBmTransaction tx) // NOSONAR method-reference target of PreparedChange.Write
    {
        FormDataPathPlanner.applyDataPathChange(MetadataScalarPreparation.formOf(target), target,
            (FormElementWriter.DataPathPlan)change.scalarValue);
        return TypeChangeDefaults.Reset.NONE;
    }

    @SuppressWarnings("unchecked")
    static TypeChangeDefaults.Reset applyUseAlways(PreparedChange change, EObject target,
        IBmTransaction tx) // NOSONAR method-reference target of PreparedChange.Write
    {
        if (!(target instanceof FormAttribute))
        {
            throw new IllegalStateException("'useAlways' is set on a form attribute only"); //$NON-NLS-1$
        }
        UseAlwaysSupport.apply(MetadataScalarPreparation.formOf(target),
            (List<UseAlwaysSupport.Plan>)change.scalarValue);
        return TypeChangeDefaults.Reset.NONE;
    }

    static TypeChangeDefaults.Reset applyExcludedCommands(PreparedChange change, EObject target,
        IBmTransaction tx) // NOSONAR method-reference target of PreparedChange.Write
    {
        ((ExcludedCommandsSupport.Plan)change.scalarValue).apply(target, change.feature);
        return TypeChangeDefaults.Reset.NONE;
    }

    static TypeChangeDefaults.Reset applyMemberValues(PreparedChange change, EObject target,
        IBmTransaction tx)
    {
        ((MetadataMemberValues.Plan)change.scalarValue).apply(target, change.feature, tx);
        return TypeChangeDefaults.Reset.NONE;
    }

    static TypeChangeDefaults.Reset applyFormChoiceValues(PreparedChange change, EObject target,
        IBmTransaction tx)
    {
        ((FormChoiceParameters.Plan)change.scalarValue).apply(target, tx);
        return TypeChangeDefaults.Reset.NONE;
    }

    @SuppressWarnings("unchecked")
    static TypeChangeDefaults.Reset applyFieldList(PreparedChange change, EObject target,
        IBmTransaction tx) // NOSONAR method-reference target of PreparedChange.Write
    {
        // Proxies by field id on the re-fetched top object, through change notifications
        // (no eSetDeliver bracket - see FieldReferences.replace).
        FieldListSupport.apply(target, change.feature, (List<String>)change.scalarValue);
        return TypeChangeDefaults.Reset.NONE;
    }

    static TypeChangeDefaults.Reset applyScalar(PreparedChange change, EObject target,
        IBmTransaction tx)
    {
        if (change.typeChange && change.scalarValue instanceof TypeDescription)
        {
            TypeDescription value = (TypeDescription)change.scalarValue;
            if (HostKind.current() == HostKind.HEADLESS)
                value = MetadataTypeSnapshot.typesInTransaction(value, tx);
            return TypeChangeDefaults.setType(target, change.feature, value, tx);
        }
        target.eSet(change.feature, change.scalarValue);
        return TypeChangeDefaults.Reset.NONE;
    }
}
