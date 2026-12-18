// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.metadata.mdclass.AdjustableBoolean;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.AdjustableBooleanEdit;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange.ContainedValue;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange;

/** Updates contained values, style bindings and per-role overrides. */
final class MetadataValueWrite
{
    private MetadataValueWrite()
    {
    }

    static TypeChangeDefaults.Reset applyStyleValue(PreparedChange change, EObject target,
        IBmTransaction tx) // NOSONAR method-reference target of PreparedChange.Write
    {
        // Keep the style item's `type` consistent with the value it now holds (Color / Font),
        // then set the freshly-built (detached) mcore Value as its containment `value`.
        if (change.styleBinding != null && change.styleBinding.typeFeature != null
            && change.styleBinding.type != null)
        {
            target.eSet(change.styleBinding.typeFeature, change.styleBinding.type);
        }
        target.eSet(change.feature, change.scalarValue);
        return TypeChangeDefaults.Reset.NONE;
    }

    static TypeChangeDefaults.Reset applyContained(PreparedChange change, EObject target,
        IBmTransaction tx)
    {
        // The referenced object is re-fetched by bmId so no live object from the
        // prepare transaction crosses this boundary; null unsets ('auto').
        EObject referenced = change.referenceBmIds == null ? null
            : MetadataCollectionWrite.requireInTx(tx, change.referenceBmIds.get(0));
        EObject value = ((ContainedValue)change.scalarValue).create(referenced);
        if (value == null)
        {
            target.eUnset(change.feature);
        }
        else
        {
            target.eSet(change.feature, value);
        }
        return TypeChangeDefaults.Reset.NONE;
    }

    private static boolean commonValue(PreparedChange change, AdjustableBooleanEdit edit, Object current)
    {
        if (edit == null)
        {
            return Boolean.TRUE.equals(change.scalarValue);
        }
        // No common flag requested. Keep the stored one or use the designer default.
        return edit.common != null ? edit.common.booleanValue()
            : !(current instanceof AdjustableBoolean flag) || flag.isCommon();
    }

    static TypeChangeDefaults.Reset applyAdjustableBoolean(PreparedChange change, EObject target,
        IBmTransaction tx)
    {
        // Reuse the contained object and rewrite only `common`, so the sibling `for`
        // overrides survive; create one only when the slot is genuinely empty. A plain
        // eSet here would replace the object and lose them (issue #382).
        AdjustableBooleanEdit edit = change.scalarValue instanceof AdjustableBooleanEdit
            ? (AdjustableBooleanEdit)change.scalarValue : null;
        Object current = target.eGet(change.feature);
        boolean common = commonValue(change, edit, current);
        if (!FormModelValues.setAdjustableBooleanFeature(target, change.feature.getName(), common))
        {
            throw new IllegalStateException("Cannot set '" + change.feature.getName() //$NON-NLS-1$
                + "': its AdjustableBoolean type cannot be instantiated"); //$NON-NLS-1$
        }
        if (edit != null && (!edit.roles.isEmpty() || !edit.roleIds.isEmpty()))
        {
            Object flag = target.eGet(change.feature);
            if (!(flag instanceof AdjustableBoolean))
            {
                throw new IllegalStateException("Cannot set the role values of '" //$NON-NLS-1$
                    + change.feature.getName() + "': it is not an AdjustableBoolean"); //$NON-NLS-1$
            }
            AdjustableBooleanSupport.applyRoleEdits((AdjustableBoolean)flag, edit.rolesIn(tx));
        }
        return TypeChangeDefaults.Reset.NONE;
    }

    static TypeChangeDefaults.Reset applyTypeExtension(PreparedChange change, EObject target,
        IBmTransaction tx)
    {
        // The extension block, never the native type: EDT's .mdo writer keeps an adopted
        // defined type's type there (issue #709).
        AdoptedPropertyRouter.applyTypeExtension(target, (AdoptedPropertyRouter.TypePlan)change.scalarValue, tx);
        return TypeChangeDefaults.Reset.NONE;
    }

    static TypeChangeDefaults.Reset applyExtendedSource(PreparedChange change, EObject target,
        IBmTransaction tx)
    {
        // The base sources plus the additions, and the state Extended - or back to None
        // (issue #710).
        AdoptedPropertyRouter.applySource(target, (AdoptedPropertyRouter.SourcePlan)change.scalarValue, tx);
        return TypeChangeDefaults.Reset.NONE;
    }
}
