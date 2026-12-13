/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Allocates identifiers across the editable form and any adopted extension objects. */
final class FormIdAllocation
{
    private FormIdAllocation()
    {
    }

    private static final int DEFAULT_EXT_FORM_OBJECT_ID = 1_000_000;

    // ---- form id allocation and repair ----------------------------------------------------------
    //
    // Three independent axes govern these passes.
    //
    // 1. ALLOCATION is WIDE; repair targets are NARROW. FormIdentifierService.getMaxId (bundle
    //    com._1c.g5.v8.dt.form) scans EcoreUtil.getAllContents(form, true), including transient
    //    containments, and filters for FormItem / AbstractFormAttribute / FormCommand. The max* scans
    //    below mirror that walk. Repair targets stay inside PersistedContents: InvalidItemIdCheck and
    //    FormComparisonParticipant.checkUniqueItemIds use FormItemIterator, while the platform's
    //    command and attribute repairs address their persisted named features. In particular,
    //    layouter-only AutoCommandBar, SelectedItemsActionsPanel and RowActionsPanel instances reserve
    //    item ids but are not repair targets. No transient containment reaches an
    //    AbstractFormAttribute or FormCommand in the form metamodel, so their wide ceilings and narrow
    //    targets currently produce the same maxima while retaining allocator parity.
    //
    // 2. Writes are OWN-ONLY on a merged extension form. Adopted/base-owned objects remain in their
    //    repair scope and reserve their ids, but only an object whose nearest adoption-state holder is
    //    unset may be renumbered.
    //
    // 3. UNIQUENESS SCOPE follows FormComparisonParticipant. Items are form-wide through
    //    checkUniqueItemIds, and commands occupy the single Form.formCommands list. Attribute repair
    //    is split by checkUniqueAttributeIds into three independent list kinds:
    //    Form.attributes (setUniqueAttributeIds), each FormAttribute.columns list
    //    (setUniqueAttributeColumnsIds), and each FormAttributeAdditionalColumns.columns list
    //    (setUniqueAttributeAdditionalColumnsIds). Its getNamedElementsToChangeIds examines only
    //    eContainer.eGet(collectionFeature), so equal attribute ids in different lists are valid.
    //    Replacement allocation remains wide, and one running maximum is shared across those scopes.

    /**
     * The next free form-attribute id = max existing {@code AbstractFormAttribute} id across the whole
     * form + 1. This is a separate EDT id space from {@code FormItem.id}.
     */
    static int nextAttributeId(EObject formModel)
    {
        EClass attributeClass = FormModelAccess.formEClass(formModel, ECLASS_ABSTRACT_FORM_ATTRIBUTE);
        if (attributeClass == null)
        {
            return 1;
        }
        int max = maxAttributeIdForAllocation(formModel, attributeClass);
        EObject extensionForm = FormIdNormalizer.liveReference(formModel, FEATURE_EXTENSION_FORM);
        if (extensionForm != null)
        {
            max = Math.max(max, maxAttributeIdForAllocation(extensionForm, attributeClass));
        }
        return max + 1;
    }

    static int maxAttributeIdForAllocation(EObject formModel, EClass attributeClass)
    {
        int max = maxAttributeId(formModel, attributeClass);
        if (hasExtensionPeer(formModel) && max < DEFAULT_EXT_FORM_OBJECT_ID)
        {
            return DEFAULT_EXT_FORM_OBJECT_ID;
        }
        return max;
    }

    /**
     * The next free form-command id = max existing {@code FormCommand} id across the whole form + 1.
     * This is a separate EDT id space from both {@code FormItem.id} and
     * {@code AbstractFormAttribute.id}.
     */
    static int nextCommandId(EObject formModel)
    {
        EClass commandClass = FormModelAccess.formEClass(formModel, ECLASS_FORM_COMMAND);
        if (commandClass == null)
        {
            return 1;
        }
        int max = maxCommandIdForAllocation(formModel, commandClass);
        EObject extensionForm = FormIdNormalizer.liveReference(formModel, FEATURE_EXTENSION_FORM);
        if (extensionForm != null)
        {
            max = Math.max(max, maxCommandIdForAllocation(extensionForm, commandClass));
        }
        return max + 1;
    }

    static int maxCommandIdForAllocation(EObject formModel, EClass commandClass)
    {
        int max = maxCommandId(formModel, commandClass);
        if (hasExtensionPeer(formModel) && max < DEFAULT_EXT_FORM_OBJECT_ID)
        {
            return DEFAULT_EXT_FORM_OBJECT_ID;
        }
        return max;
    }

    /**
     * WIDE on purpose - question 1 of the block comment above: {@code eAllContents()} mirrors the
     * platform's own {@code FormIdentifierService.getMaxId}, which scans
     * {@code EcoreUtil.getAllContents(form, true)}.
     *
     * <p>For the command space this is PARITY rather than a measurable difference: the inferred
     * {@code FormStandardCommand} is not a {@code FormCommand} and carries no {@code id}, and no
     * other transient containment reaches one, so a narrowed scan would return the same number on
     * any form the shipped metamodel can produce. It stays wide so that all three id spaces answer
     * "which ids are taken" exactly as the platform does.</p>
     */
    private static int maxCommandId(EObject formModel, EClass commandClass)
    {
        int max = 0;
        for (TreeIterator<EObject> it = formModel.eAllContents(); it.hasNext();)
        {
            EObject obj = it.next();
            if (commandClass.isInstance(obj))
            {
                max = Math.max(max, FormModelValues.intFeature(obj, FEATURE_ID));
            }
        }
        return max;
    }

    /** WIDE on purpose - see {@link #maxCommandId} and the block comment above. */
    private static int maxAttributeId(EObject formModel, EClass attributeClass)
    {
        int max = 0;
        for (TreeIterator<EObject> it = formModel.eAllContents(); it.hasNext();)
        {
            EObject obj = it.next();
            if (attributeClass.isInstance(obj))
            {
                max = Math.max(max, FormModelValues.intFeature(obj, FEATURE_ID));
            }
        }
        return max;
    }

    private static boolean hasExtensionPeer(EObject formModel)
    {
        return FormIdNormalizer.liveReference(formModel, FEATURE_BASE_FORM) != null
            || FormIdNormalizer.liveReference(formModel, FEATURE_EXTENSION_FORM) != null;
    }

    /**
     * The next free form-item id = max existing {@code FormItem} id across the whole form + 1.
     * WIDE on purpose - see {@link #maxCommandId} and the block comment above. This is the one id
     * space where the computed branches actually carry ids: the layouter's {@code AutoCommandBar},
     * {@code SelectedItemsActionsPanel} and {@code RowActionsPanel} are {@code FormItem}s reachable
     * only through transient containments, and the platform counts them as taken.
     */
    static int nextItemId(EObject formModel)
    {
        EClassifier formItem = formModel.eClass().getEPackage().getEClassifier(ECLASS_FORM_ITEM);
        boolean filter = formItem instanceof EClass;
        int max = 0;
        for (TreeIterator<EObject> it = formModel.eAllContents(); it.hasNext();)
        {
            EObject obj = it.next();
            if (filter && !((EClass)formItem).isInstance(obj))
            {
                continue;
            }
            EStructuralFeature idFeature = obj.eClass().getEStructuralFeature(FEATURE_ID);
            if (idFeature != null && obj.eGet(idFeature) instanceof Integer)
            {
                max = Math.max(max, ((Integer)obj.eGet(idFeature)).intValue());
            }
        }
        return max + 1;
    }
}
