/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;

/** Renumbers visual items while reserving the predefined command bar identifier. */
final class FormItemIds
{
    private FormItemIds()
    {
    }

    /**
     * Repairs the form-wide {@code FormItem.id} invariant before validation/export sees the model.
     * The form root's predefined {@code autoCommandBar} has the platform sentinel {@code -1}; every
     * other PERSISTED form item, including designer auto-children such as {@code contextMenu} and
     * {@code extendedTooltip}, keeps any unique non-zero id, matching EDT's
     * {@code FormIdentifierService.hasValidId(FormItem)} rule used by {@code InvalidItemIdCheck}.
     * Zero and duplicate ids receive a new positive id in that same form-wide space. Items that
     * exist only behind a computed containment are left exactly as the layouter made them - they are
     * counted when the ceiling is computed, but never rewritten.
     *
     * <p>This is the pair where the wide/narrow split is observable, so the two jobs run as two
     * separate passes - see the block comment above. The ceiling comes from a WIDE pass, because the
     * layouter's {@code AutoCommandBar}, {@code SelectedItemsActionsPanel} and
     * {@code RowActionsPanel} are {@code FormItem}s that hold real ids behind transient
     * containments and the platform counts them as taken. The repair targets come from a NARROW
     * pass, because the platform's own validation and repair paths (its {@code form-invalid-item-id}
     * diagnostic and its merge-time {@code checkUniqueItemIds}) judge and rewrite only what
     * {@code FormItemIterator} yields, and that follows persisted children only. Renumbering a computed item would write into an object that
     * is never serialized, and - worse - on an id collision between a layouter item and an authored
     * one it would let visit order decide which of the two keeps its id.
     *
     * <p>The form root's own {@code autoCommandBar} is a PERSISTED containment, so it stays visible
     * to the narrow pass and keeps its {@code -1} sentinel. The sentinel still passes through the
     * shared integer setter when the root is adopted; its equality guard avoids dirtying a bar that
     * already holds {@code -1}.</p>
     * Package-visible for the headless unit test.
     */
    static void normalizeFormItemIds(EObject formModel)
    {
        EPackage pkg = formModel.eClass().getEPackage();
        EClassifier formItem = pkg != null ? pkg.getEClassifier(ECLASS_FORM_ITEM) : null;
        if (!(formItem instanceof EClass))
        {
            return;
        }

        EClass formItemClass = (EClass)formItem;
        EObject rootAutoCommandBar = FormModelAccess.singleReference(formModel, FEATURE_AUTO_COMMAND_BAR);
        int max = maxItemId(formModel, formItemClass, rootAutoCommandBar);
        List<EObject> items = new ArrayList<>();
        for (EObject obj : PersistedContents.descendants(formModel))
        {
            if (formItemClass.isInstance(obj))
            {
                items.add(obj);
            }
        }

        Set<Integer> seen = new HashSet<>();
        if (rootAutoCommandBar != null && formItemClass.isInstance(rootAutoCommandBar))
        {
            FormModelValues.setIntFeature(rootAutoCommandBar, FEATURE_ID, -1);
            seen.add(Integer.valueOf(-1));
        }
        FormIdNormalizer.reserveAdoptedIds(items, seen);

        for (EObject item : items)
        {
            max = assignItemId(item, rootAutoCommandBar, seen, max);
        }
    }

    /**
     * The highest {@code FormItem.id} anywhere in the LIVE form - the ceiling
     * {@link #normalizeFormItemIds} numbers up from. WIDE on purpose: this answers "which ids are
     * taken", which the platform decides over the whole live model
     * ({@code FormIdentifierService.getMaxId} scans {@code EcoreUtil.getAllContents(form, true)}),
     * so the layouter items behind transient containments must be counted here even though they are
     * never eligible for renumbering.
     *
     * <p>{@code rootAutoCommandBar} is excluded because it carries the platform sentinel
     * {@code -1} rather than an allocated id.</p>
     *
     * @param formModel the form root to scan
     * @param formItemClass the resolved {@code FormItem} EClass
     * @param rootAutoCommandBar the form root's own command bar, or {@code null}
     * @return the highest id found, or {@code 0} when the form holds no numbered item
     */
    private static int maxItemId(EObject formModel, EClass formItemClass, EObject rootAutoCommandBar)
    {
        int max = 0;
        for (TreeIterator<EObject> it = formModel.eAllContents(); it.hasNext();)
        {
            EObject obj = it.next();
            if (formItemClass.isInstance(obj) && obj != rootAutoCommandBar)
            {
                max = Math.max(max, FormModelValues.intFeature(obj, FEATURE_ID));
            }
        }
        return max;
    }

    /**
     * Keeps a unique non-zero id, as EDT's {@code FormIdentifierService.hasValidId(FormItem)} does,
     * or assigns {@code item} a new positive id unique within {@code seen}. Skips the form root's
     * {@code autoCommandBar}, which keeps the platform sentinel {@code -1}, then advances and returns
     * the running {@code max}. Early-returns keep the per-item
     * logic free of loop {@code continue}s.
     */
    private static int assignItemId(EObject item, EObject rootAutoCommandBar, Set<Integer> seen, int max)
    {
        if (item == rootAutoCommandBar)
        {
            return max;
        }
        int id = FormModelValues.intFeature(item, FEATURE_ID);
        if (id != 0 && seen.add(Integer.valueOf(id)))
        {
            return max;
        }
        if (!FormIdNormalizer.isFormObjectRenumberable(item))
        {
            return max;
        }
        do
        {
            max++;
        }
        while (max <= 0 || seen.contains(Integer.valueOf(max)));
        FormModelValues.setIntFeature(item, FEATURE_ID, max);
        seen.add(Integer.valueOf(max));
        return max;
    }
}
