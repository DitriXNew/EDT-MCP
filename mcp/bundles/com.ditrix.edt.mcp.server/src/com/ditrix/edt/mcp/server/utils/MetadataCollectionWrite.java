// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.List;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.EMap;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.ReferenceValue;
import com._1c.g5.v8.dt.mcore.StringValue;
import com._1c.g5.v8.dt.mcore.Value;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.McoreValuePreparation;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange;

/** Replaces localized values and model lists with transaction-local references. */
final class MetadataCollectionWrite
{
    private MetadataCollectionWrite()
    {
    }

    @SuppressWarnings("unchecked")
    static TypeChangeDefaults.Reset applyLocalized(PreparedChange change, EObject target,
        IBmTransaction tx) // NOSONAR method-reference target of PreparedChange.Write
    {
        Object map = target.eGet(change.feature);
        if (!(map instanceof EMap))
        {
            throw new IllegalStateException("Localized feature '" + change.feature.getName() //$NON-NLS-1$
                + "' is not a map"); //$NON-NLS-1$
        }
        ((EMap<String, String>)map).put(change.localizedLanguage, change.localizedValue);
        return TypeChangeDefaults.Reset.NONE;
    }

    static TypeChangeDefaults.Reset applyReference(PreparedChange change, EObject target,
        IBmTransaction tx)
    {
        // BM normalizes the target to its in-tx counterpart by bmId on set.
        target.eSet(change.feature, requireInTx(tx, change.referenceBmIds.get(0)));
        return TypeChangeDefaults.Reset.NONE;
    }

    @SuppressWarnings("unchecked")
    static TypeChangeDefaults.Reset applyManyReference(PreparedChange change, EObject target,
        IBmTransaction tx)
    {
        // Replace the whole list (a plain, non-containment cross-reference list, so add()
        // only links the target - it does not reparent it).
        EList<EObject> list = (EList<EObject>)target.eGet(change.feature);
        list.clear();
        for (Long id : change.referenceBmIds)
        {
            list.add(requireInTx(tx, id));
        }
        return TypeChangeDefaults.Reset.NONE;
    }

    @SuppressWarnings("unchecked")
    static TypeChangeDefaults.Reset applyManyEnum(PreparedChange change, EObject target,
        IBmTransaction tx) // NOSONAR method-reference target of PreparedChange.Write
    {
        // Replace the whole attribute list; every element was resolved to this feature's
        // enum instance during preparation, before the write transaction opened.
        EList<Object> list = (EList<Object>)target.eGet(change.feature);
        list.clear();
        list.addAll((List<Object>)change.scalarValue);
        return TypeChangeDefaults.Reset.NONE;
    }

    @SuppressWarnings("unchecked")
    static TypeChangeDefaults.Reset applyMcoreValueList(PreparedChange change, EObject target,
        IBmTransaction tx)
    {
        // Replace the whole containment list. ReferenceValue wrappers are created only
        // here, after re-fetching their XDTO-package target in this transaction.
        EList<Value> list = (EList<Value>)target.eGet(change.feature);
        list.clear();
        for (McoreValuePreparation prepared :
            (List<McoreValuePreparation>)change.scalarValue)
        {
            if (prepared.referenceBmId != null)
            {
                ReferenceValue reference = McoreFactory.eINSTANCE.createReferenceValue();
                reference.setValue(requireInTx(tx, prepared.referenceBmId.longValue()));
                list.add(reference);
            }
            else
            {
                StringValue string = McoreFactory.eINSTANCE.createStringValue();
                string.setValue(prepared.namespaceUri);
                list.add(string);
            }
        }
        return TypeChangeDefaults.Reset.NONE;
    }

    /** Re-fetches a reference target inside the tx, failing clearly if it has gone (rolls back). */
    static EObject requireInTx(IBmTransaction tx, long bmId)
    {
        EObject t = (EObject)tx.getObjectById(bmId);
        if (t == null)
        {
            throw new IllegalStateException("Reference target is no longer in the transaction"); //$NON-NLS-1$
        }
        return t;
    }
}
