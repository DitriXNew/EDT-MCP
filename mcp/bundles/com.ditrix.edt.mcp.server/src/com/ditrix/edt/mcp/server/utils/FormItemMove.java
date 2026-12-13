/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.Kind;
import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Checks containment and placement constraints before moving or reordering a visual item. */
public final class FormItemMove
{
    private FormItemMove()
    {
    }

    /** The form-model interface that declares {@code items} (Form, every Group, Table, Addition). */
    private static final String ECLASS_FORM_ITEM_CONTAINER = "FormItemContainer"; //$NON-NLS-1$

    /**
     * Moves an EXISTING visual form item under a new parent container (the form root for a blank
     * {@code parentName}, the auto command bar for the {@code AutoCommandBar} token, a named item
     * otherwise), appending it at the end - the position-less variant of
     * {@link #moveItem(EObject, EObject, String, String, String)}.
     *
     * @return {@code null} on success, or a human-readable error message
     */
    public static String moveItem(EObject formModel, EObject item, String parentName)
    {
        return moveItem(formModel, item, parentName, null, null);
    }

    /**
     * Moves an EXISTING visual form item under a new parent container and/or to a new position among
     * the destination's children. The parent resolves like a create ({@code containerFor}): the form
     * root for a blank {@code parentName} OR the form's own name ({@code formName}), the auto command
     * bar for the {@code AutoCommandBar} token, a named container otherwise - with the same placement
     * validation a create applies. A button's type is re-derived when it crosses a command-bar
     * boundary (CommandBarButton &harr; UsualButton). The designer's auto-children (tooltips /
     * context menus / command bars) are not movable. The {@code position} spec ({@code first} /
     * {@code last} / {@code before:&lt;name&gt;} / {@code after:&lt;name&gt;} / a 0-based FINAL
     * integer index, see {@link FormMovePosition#resolveMovePosition}) picks the insertion index; {@code null}
     * appends at the end. Must run inside a BM write transaction on the tx-bound form model.
     *
     * @return {@code null} on success, or a human-readable error message (a malformed position spec
     *     THROWS a {@code RuntimeException} carrying the user-facing message instead)
     */
    public static String moveItem(EObject formModel, EObject item, String parentName, String position,
        String formName)
    {
        boolean toRoot = parentName == null || parentName.isEmpty()
            || (formName != null && parentName.equalsIgnoreCase(formName));
        EObject container = toRoot ? formModel : FormItemPlacement.containerFor(formModel, parentName);
        if (container == null)
        {
            return FormItemPlacement.parentNotFound(parentName);
        }
        return moveItemInto(formModel, item, container,
            toRoot ? "the form root" : parentName, position); //$NON-NLS-1$
    }

    /**
     * Resolves the moved item BY NAME - rejecting an AMBIGUOUS name (more than one match anywhere in
     * the form-item tree) instead of silently moving the first match - then delegates to the
     * container-resolving move. This is the {@code modify_metadata} entry point and implements its
     * 'parent' contract: {@code null} keeps the CURRENT container (a pure reorder); blank or the
     * form's own name means the form ROOT; anything else resolves like a create parent (a group /
     * table / {@code AutoCommandBar} / ...).
     *
     * @param formModel the editable form content model (tx-bound)
     * @param itemName the programmatic name of the item to move
     * @param targetParent the destination container name; blank or equal to {@code formName} means
     *     the form root; {@code null} keeps the item in its current container (reorder in place)
     * @param position the destination position spec, or {@code null} to append at the end
     * @param formName the MD-form Name (matching it as {@code targetParent} means the form root)
     * @return a human-readable description of where the item ended up (e.g. {@code "group 'Main' at
     *     index 1"})
     * @throws RuntimeException with a user-facing message on any rejection (the calling write lambda
     *     rolls back with no partial mutation)
     */
    public static String moveItem(EObject formModel, String itemName, String targetParent,
        String position, String formName)
    {
        EObject item = FormItemLookup.findUniqueItem(formModel, itemName);
        if (item == null)
        {
            throw Refusals.argument("Form item not found: '" + itemName //$NON-NLS-1$
                + "'. Use get_metadata_details on the form to inspect its items."); //$NON-NLS-1$
        }
        return moveResolvedItem(formModel, item, itemName, targetParent, position, formName);
    }

    /**
     * Moves an ALREADY-RESOLVED form item - the entry point for an FQN-addressed move, whose item must
     * come from {@link FormMemberLookup#resolveUniqueFormMember} so the address's KIND is verified (issue #343). The
     * by-name {@link #moveItem(EObject, String, String, String, String)} above is the kind-UNCHECKED
     * primitive and must not be used to serve a caller-supplied FQN.
     *
     * @param formModel the editable form content model (tx-bound)
     * @param item the item to move, already resolved on {@code formModel}
     * @param itemName the item's programmatic name (for the error messages)
     * @param targetParent the destination container name; blank or equal to {@code formName} means
     *     the form root; {@code null} keeps the item in its current container (reorder in place)
     * @param position the destination position spec, or {@code null} to append at the end
     * @param formName the MD-form Name (matching it as {@code targetParent} means the form root)
     * @return a human-readable description of where the item ended up
     * @throws RuntimeException with a user-facing message on any rejection
     */
    public static String moveResolvedItem(EObject formModel, EObject item, String itemName,
        String targetParent, String position, String formName) // NOSONAR signature is inherent: the resolved item AND its name are both needed (the name only for the messages)
    {
        String err;
        if (targetParent == null)
        {
            // Reorder in place: the destination is the item's CURRENT container.
            EObject container = item.eContainer();
            if (container == null)
            {
                // Both raises here are refusals from OUR validation, so they are marked and log
                // at INFO without a stack; an unmarked failure keeps its ERROR and its stack.
                throw Refusals.state("Form item '" + itemName //$NON-NLS-1$
                    + "' has no parent container and cannot be moved."); //$NON-NLS-1$
            }
            err = moveItemInto(formModel, item, container, FormItemPlacement.containerLabel(formModel, container),
                position);
        }
        else
        {
            err = moveItem(formModel, item, targetParent, position, formName);
        }
        if (err != null)
        {
            // A refusal: the move core RAISES a model failure (modelLacks) and only RETURNS a
            // caller refusal, so a returned string is always the caller being told no.
            throw Refusals.argument(err);
        }
        return FormItemPlacement.destinationOf(formModel, item);
    }

    /**
     * The shared move core: validates the item and the destination (the designer-parity guards a
     * create applies), resolves the insertion index, performs the containment move and re-derives a
     * button's type. ALL validation precedes the first mutation, so an error leaves the model
     * untouched (and the surrounding BM transaction rolls back clean).
     */
    private static String moveItemInto(EObject formModel, EObject item, EObject container,
        String parentLabel, String position)
    {
        String error = movableItemError(formModel, item);
        if (error != null)
        {
            return error;
        }
        String invalid = placementError(item, container, parentLabel);
        if (invalid != null)
        {
            return invalid;
        }
        EStructuralFeature itemsFeature = container.eClass().getEStructuralFeature(FEATURE_ITEMS);
        if (!(itemsFeature instanceof EReference) || !itemsFeature.isMany())
        {
            if (container == formModel || FormMemberKinds.isOrInherits(container.eClass(), ECLASS_FORM_ITEM_CONTAINER))
            {
                // The root and every declared item container always carry the list: the model's shape.
                throw FormModelAccess.modelLacks("The form model's " + container.eClass().getName() + "." + FEATURE_ITEMS //$NON-NLS-1$ //$NON-NLS-2$
                    + " is not an item list."); //$NON-NLS-1$
            }
            return "The parent '" + parentLabel + "' (" + container.eClass().getName() //$NON-NLS-1$ //$NON-NLS-2$
                + ") cannot hold nested items."; //$NON-NLS-1$
        }
        return moveValidatedItem(item, container, itemsFeature, position);
    }

    private static String movableItemError(EObject formModel, EObject item)
    {
        EClassifier formItem = formModel.eClass().getEPackage().getEClassifier(ECLASS_FORM_ITEM);
        if (!(formItem instanceof EClass))
        {
            // Split from the instance check below: OUR constant not resolving is model drift, and
            // folding it into the refusal would report a platform break as the caller's mistake.
            throw FormModelAccess.modelLacks("The form model does not expose a " + ECLASS_FORM_ITEM //$NON-NLS-1$
                + " classifier."); //$NON-NLS-1$
        }
        if (!((EClass)formItem).isInstance(item))
        {
            return "Only a visual form item (field / button / group / decoration / table) can be " //$NON-NLS-1$
                + "moved; '" + item.eClass().getName() //$NON-NLS-1$
                + "' is not one. Attributes and commands have no visual parent."; //$NON-NLS-1$
        }
        if (item.eContainmentFeature() == null
            || !FEATURE_ITEMS.equals(item.eContainmentFeature().getName()))
        {
            return "'" + FormModelValues.stringFeature(item, FEATURE_NAME) + "' is a designer auto-child (" //$NON-NLS-1$ //$NON-NLS-2$
                + item.eClass().getName() + ") and cannot be moved."; //$NON-NLS-1$
        }
        return null;
    }

    private static String placementError(EObject item, EObject container, String parentLabel)
    {
        if (container == item)
        {
            return "An item cannot become its own parent."; //$NON-NLS-1$
        }
        for (EObject ancestor = container; ancestor != null; ancestor = ancestor.eContainer())
        {
            if (ancestor == item)
            {
                return "Cannot move '" + FormModelValues.stringFeature(item, FEATURE_NAME) //$NON-NLS-1$
                    + "' into its own contained item '" + parentLabel //$NON-NLS-1$
                    + "': an item cannot be moved into itself or its own descendant."; //$NON-NLS-1$
            }
        }
        Kind kind = FormItemPlacement.kindForEClass(item.eClass().getName());
        if (kind != null)
        {
            String invalid = FormItemPlacement.validatePlacement(kind, container, parentLabel);
            if (invalid != null)
            {
                return invalid;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static String moveValidatedItem(EObject item, EObject container, EStructuralFeature itemsFeature,
        String position)
    {
        EList<EObject> destItems = (EList<EObject>)container.eGet(itemsFeature);
        // Resolve the index BEFORE any mutation (a bad position spec throws and leaves the model
        // untouched). The sibling names EXCLUDE the moved item, so the integer index is the desired
        // FINAL 0-based position in both the reorder-in-place and the cross-container case.
        List<String> destNames = new ArrayList<>(destItems.size());
        for (EObject sibling : destItems)
        {
            if (sibling != item)
            {
                destNames.add(FormModelValues.stringFeature(sibling, FEATURE_NAME));
            }
        }
        int index = FormMovePosition.resolveMovePosition(position, destNames, FormModelValues.stringFeature(item, FEATURE_NAME));
        EList<EObject> sourceItems =
            (EList<EObject>)item.eContainer().eGet(item.eContainmentFeature());
        sourceItems.remove(item);
        if (index < 0 || index > destItems.size())
        {
            index = destItems.size();
        }
        destItems.add(index, item);
        if (ELEM_BUTTON.equals(item.eClass().getName()))
        {
            FormEnumValues.setEnumFeature(item, FEATURE_TYPE,
                FormItemChildren.isCommandBarContext(container) ? "CommandBarButton" : "UsualButton"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }
}
