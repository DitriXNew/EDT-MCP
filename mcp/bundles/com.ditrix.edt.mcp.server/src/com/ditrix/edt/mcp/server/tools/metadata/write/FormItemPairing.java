/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com.ditrix.edt.mcp.server.tools.metadata.write.FormMemberPreparation.HolderChange;
import com.ditrix.edt.mcp.server.utils.FormAttributeExtInfo;

public final class FormItemPairing
{
    private FormItemPairing() { }

    /**
     * Re-pairs a form member's nested {@code <extInfo>} with the classifier the change just set, in the
     * SAME transaction, so the member is never persisted half-built (issue #369). Two classifiers do
     * this, and only these two:
     * <ul>
     * <li>a form ATTRIBUTE's {@code valueType} - a {@code ValueList} needs a {@code ValueListExtInfo},
     * a {@code SpreadsheetDocument} a {@code SpreadsheetDocumentExtInfo}, ... ({@link
     * FormAttributeExtInfo#syncAttributeExtInfo});</li>
     * <li>a form ITEM's {@code type} - a {@code Picture} decoration needs a
     * {@code PictureDecorationExtInfo}, a {@code CheckBoxField} a {@code CheckBoxFieldExtInfo}, ...
     * ({@link com.ditrix.edt.mcp.server.utils.FormItemPairing#syncItemExtInfo}).</li>
     * </ul>
     * A change that lands ON the extInfo is never a classifier change (it is a property INSIDE the
     * holder), and {@link FormBatchRules#formTypeExtInfoComboError} has already refused mixing the two in one call.
     * Both syncs no-op for a member with no {@code extInfo} feature (an attribute COLUMN, a Button).
     *
     * @param hc the change that was just applied
     * @param formModel the editable content form
     * @param member the form member the change landed on
     * @param lostHandlers collects the bindings an ext-info node took with it when the new type
     *            pairs with none to carry them into (issue #601)
     * @param initializedDefaults collects the size defaults set on a fresh item ext-info (issue #1050)
     * @return {@code true} when an extInfo is now attached (so the caller can report it as applied)
     */
    static boolean syncExtInfoAfter(HolderChange hc, EObject formModel, EObject member,
        List<String> lostHandlers, List<String> initializedDefaults)
    {
        if (hc.onExtInfo)
        {
            return false;
        }
        if (hc.change.isTypeChange())
        {
            return FormAttributeExtInfo.syncAttributeExtInfo(formModel, member) != null;
        }
        if ("type".equalsIgnoreCase(hc.change.featureName())) //$NON-NLS-1$
        {
            return com.ditrix.edt.mcp.server.utils.FormItemPairing.syncItemExtInfo(formModel, member, lostHandlers, initializedDefaults) != null;
        }
        return false;
    }

    /** The item's display kind (its {@code type} enum value), or {@code null} when it has none. */
    public static Object itemKindOf(EObject item)
    {
        EStructuralFeature feature = item == null ? null : item.eClass().getEStructuralFeature("type"); //$NON-NLS-1$
        return feature instanceof EAttribute && !feature.isMany() ? item.eGet(feature) : null;
    }

    /** The item's kind and its ext-info class together: the two decide which events it publishes. */
    public static List<Object> itemPairingOf(EObject item)
    {
        EStructuralFeature extFeature = item == null ? null : item.eClass().getEStructuralFeature("extInfo"); //$NON-NLS-1$
        Object ext = extFeature instanceof EReference && !extFeature.isMany() ? item.eGet(extFeature) : null;
        return Arrays.asList(itemKindOf(item), ext instanceof EObject ? ((EObject)ext).eClass().getName() : null);
    }

    /**
     * Whether a kind write really changed what the item publishes: a new kind, or the same kind whose
     * stale ext-info was repaired. Rewriting an already-consistent pairing prunes no binding.
     */
    public static boolean pairingChanged(boolean kindWritten, List<Object> pairingBefore, EObject item)
    {
        return kindWritten && !Objects.equals(pairingBefore, itemPairingOf(item));
    }

    /** Whether this change writes a form ITEM's display KIND - the {@code type} enum on the item. */
    static boolean writesItemKind(HolderChange hc)
    {
        return !hc.onExtInfo && !hc.change.isTypeChange()
            && "type".equalsIgnoreCase(hc.change.featureName()); //$NON-NLS-1$
    }

    /**
     * Whether this change decides the FORM ROOT's ext-info - a write of the {@code main} flag, and
     * nothing else. The platform re-derives that node from one place only
     * ({@code FormAttributeService.setMainAttribute}); a retype of the main attribute goes to
     * {@code setTypeDescription}, which never touches the root node.
     */
    static boolean decidesFormExtInfo(HolderChange hc)
    {
        return !hc.onExtInfo && ModifyMetadataService.PROP_MAIN.equalsIgnoreCase(hc.change.featureName());
    }
}
