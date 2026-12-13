/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EObject;

/** Searches the visual item tree and detects ambiguous names. */
final class FormItemLookup
{
    private FormItemLookup()
    {
    }

    /**
     * Finds a form item by name anywhere in the form-item tree (the same persisted-containment walk
     * {@code findItem} uses: items, command bars, context menus, tooltips), REJECTING an ambiguous
     * name (more than one match) with a clear error rather than silently picking the first match.
     * Returns the unique match, or {@code null} when none exists.
     */
    static EObject findUniqueItem(EObject formModel, String name)
    {
        EClassifier formItem = formModel.eClass().getEPackage().getEClassifier(ECLASS_FORM_ITEM);
        if (!(formItem instanceof EClass))
        {
            return null;
        }
        List<EObject> matches = new ArrayList<>();
        collectItemsByName(formModel, name, (EClass)formItem, matches);
        if (matches.size() > 1)
        {
            throw Refusals.argument("Form item name '" + name //$NON-NLS-1$
                + "' is ambiguous (it matches more than one item)."); //$NON-NLS-1$
        }
        return matches.isEmpty() ? null : matches.get(0);
    }

    /**
     * Collects every {@code FormItem} in the AUTHORED tree whose name matches (case-insensitive),
     * over the same persisted-containment walk (and for the same reasons) as {@link #findItemIn} -
     * so the ambiguity verdict is passed on exactly the items the by-name search can return.
     */
    private static void collectItemsByName(EObject container, String name, EClass formItem,
        List<EObject> out)
    {
        Deque<EObject> pending = new ArrayDeque<>();
        pushFormItems(container, formItem, pending);
        while (!pending.isEmpty())
        {
            EObject item = pending.pop();
            if (name.equalsIgnoreCase(FormModelValues.stringFeature(item, FEATURE_NAME)))
            {
                out.add(item);
            }
            pushFormItems(item, formItem, pending);
        }
    }

    /**
     * Depth-first search of the AUTHORED {@code FormItem} tree for an item by its (form-wide unique)
     * programmatic name. Walks every PERSISTED containment that holds form items - the {@code items}
     * tree, the {@code autoCommandBar} (form- and table-level), context menus, extended tooltips, the
     * table additions - by filtering {@link PersistedContents} to {@code FormItem} instances.
     *
     * <p>Deliberately NOT {@code eContents()}: that list evaluates the derived and transient
     * containments too, and in this metamodel they are computations, not empty slots. Measured on an
     * EDT 2026.2 catalog item form, the computed containments across the whole item tree handed back
     * 24 objects - the BSL {@code ContextDef}, the 22 inferred standard commands, the global
     * command-source marker - and not one of them was a {@code FormItem}.</p>
     *
     * <p>That is one form, not a proof. What makes the narrowing safe in general is PERSISTENCE: a
     * form write lands in {@code Form.form}, so an element the model does not persist - the
     * layouter-only {@code topCommandBar} / {@code bottomCommandBar} / {@code fABCommandBar} and the
     * {@code SelectedItemsActionsPanel} / {@code RowActionsPanel} pair, should EDT ever fill them -
     * is one no caller could have created and no edit could keep. Resolving such an element would
     * only make a vanishing write look successful (issue #350).</p>
     *
     * <p>Traversal is an explicit stack, not recursion - a {@code StackOverflowError} is an
     * {@link Error} no {@code catch (Exception)} above would stop. It carries NO node budget on
     * purpose: a truncated search would answer "not found" for an item that exists, and the callers
     * turn that into a duplicate name or a wrong-target edit.</p>
     */
    static EObject findItem(EObject root, String name)
    {
        EClassifier formItem = root.eClass().getEPackage().getEClassifier(ECLASS_FORM_ITEM);
        if (!(formItem instanceof EClass))
        {
            return null;
        }
        return findItemIn(root, name, (EClass)formItem);
    }

    private static EObject findItemIn(EObject container, String name, EClass formItem)
    {
        Deque<EObject> pending = new ArrayDeque<>();
        pushFormItems(container, formItem, pending);
        while (!pending.isEmpty())
        {
            EObject item = pending.pop();
            if (name.equalsIgnoreCase(FormModelValues.stringFeature(item, FEATURE_NAME)))
            {
                return item;
            }
            pushFormItems(item, formItem, pending);
        }
        return null;
    }

    /**
     * Pushes the {@code FormItem}s among {@code parent}'s PERSISTED children so they pop in metamodel
     * order, keeping the walks above depth-first, left to right. The single place both form-item
     * searches learn what a child is, so they cannot drift apart.
     *
     * @param parent the object whose containments to follow
     * @param formItem the {@code FormItem} EClass of the form instance's own EPackage
     * @param pending the traversal stack
     */
    static void pushFormItems(EObject parent, EClass formItem, Deque<EObject> pending)
    {
        List<EObject> children = PersistedContents.of(parent);
        for (int i = children.size() - 1; i >= 0; i--)
        {
            EObject child = children.get(i);
            if (formItem.isInstance(child))
            {
                pending.push(child);
            }
        }
    }

    static EObject findByName(EList<EObject> list, String name)
    {
        for (EObject e : list)
        {
            if (name.equalsIgnoreCase(FormModelValues.stringFeature(e, FEATURE_NAME)))
            {
                return e;
            }
        }
        return null;
    }
}
