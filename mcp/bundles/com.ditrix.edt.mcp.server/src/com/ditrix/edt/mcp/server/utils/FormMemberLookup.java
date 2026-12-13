/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.FormMemberRef;
import static com.ditrix.edt.mcp.server.utils.FormElementWriter.Kind;
import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import org.eclipse.emf.ecore.EObject;

/** Resolves named members within each form namespace. */
public final class FormMemberLookup
{
    private FormMemberLookup()
    {
    }

    /**
     * Finds a form item by its (form-wide unique) programmatic name anywhere in the {@code items}
     * tree, or {@code null}. Used to resolve the owner of an item-level event handler. Must be called
     * on the transaction-bound form model.
     */
    public static EObject findFormItem(EObject formModel, String name)
    {
        return FormItemLookup.findItem(formModel, name);
    }

    /**
     * Finds a form item by name like {@link #findFormItem}, but REJECTS an ambiguous name (more than
     * one match anywhere in the form-item tree) by throwing a {@code RuntimeException} with a
     * user-facing message instead of silently returning the first match. The strict resolver for
     * write paths that mutate the named item (e.g. re-pointing a button's command). Returns the
     * unique match, or {@code null} when none exists. Call on the tx-bound form model.
     */
    public static EObject findUniqueFormItem(EObject formModel, String name)
    {
        return FormItemLookup.findUniqueItem(formModel, name);
    }

    /** Finds a form ATTRIBUTE by programmatic name, or {@code null}. Call on the tx-bound form model. */
    public static EObject findFormAttribute(EObject formModel, String name)
    {
        return FormItemLookup.findByName(FormModelAccess.referenceList(formModel, FEATURE_ATTRIBUTES), name);
    }

    /** Finds a form COMMAND by programmatic name, or {@code null}. Call on the tx-bound form model. */
    public static EObject findFormCommand(EObject formModel, String name)
    {
        return FormItemLookup.findByName(FormModelAccess.referenceList(formModel, FEATURE_FORM_COMMANDS), name);
    }

    /**
     * Whether {@code member} is a form PARAMETER.
     *
     * <p>Asked by the retype guards that are about DATA BINDING - orphaned columns, tables
     * bound to a collection attribute. Those identify their subject by its data path, which is
     * built from the NAME alone, and a parameter shares no namespace with an attribute: a
     * parameter named {@code Rows} therefore answered for the ATTRIBUTE {@code Rows} and its
     * bound table, refusing a perfectly legal retype with a message about a different member
     * (issue #396 review). Nothing binds to a parameter by data path, so those guards simply do
     * not apply to one.</p>
     *
     * @param member the resolved form member, may be {@code null}
     * @return {@code true} for a FormParameter
     */
    public static boolean isFormParameter(EObject member)
    {
        return member != null && FormMemberKinds.isOrInherits(member.eClass(), ECLASS_FORM_PARAMETER);
    }

    /**
     * Finds a form PARAMETER by programmatic name, or {@code null}. Call on the tx-bound form
     * model. A parameter lives in the form's own {@code parameters} containment, so - like an
     * attribute and a command, and unlike every visual kind - it is never found in the items tree.
     *
     * @param formModel the tx-bound form content model
     * @param name the programmatic name
     * @return the parameter, or {@code null}
     */
    public static EObject findFormParameter(EObject formModel, String name)
    {
        return FormItemLookup.findByName(FormModelAccess.referenceList(formModel, FEATURE_PARAMETERS), name);
    }

    /**
     * Resolves a form member EObject from a parsed member ref on the tx-bound form model: ATTRIBUTE
     * &rarr; the attributes list, COMMAND &rarr; the formCommands list, anything else (Field / Button /
     * Group / Decoration / Table / ...) &rarr; the items tree by name. Returns {@code null} if no such
     * member exists. A handler ref is NOT a member - resolve it via {@link FormEventBinding#findFormHandler} on the
     * appropriate container.
     *
     * <p>The KIND is part of the resolution, not a hint: the items tree is searched by NAME (names are
     * form-wide unique across kinds), so the match is accepted only when its concrete EClass really
     * denotes the requested kind ({@link FormMemberKinds#matchesKindToken}). A foreign kind
     * ({@code ...Form.F.Button.Price} for a FIELD named {@code Price}) and a misspelt one
     * ({@code Fielld.Price}) therefore resolve to {@code null} instead of silently addressing the
     * element that happens to bear the name - which sent {@code delete_metadata} at the wrong element
     * (issue #343). {@link FormAddressAdvice#kindMismatchAdvice} turns that {@code null} into an error that names the
     * kind the element actually has.</p>
     */
    public static EObject resolveFormMember(EObject formModel, FormMemberRef ref)
    {
        Kind kind = FormKindTokens.kindForToken(ref.kindToken);
        if (ref.isAttributeColumn())
        {
            return FormItemLookup.findByName(FormColumnLookup.columnSiblingsOf(formModel, ref), ref.name);
        }
        if (kind == Kind.COLUMN)
        {
            // A bare 'Column.Name' names no owner, so it addresses nothing. Falling through would
            // reach findFormItem and silently hit a VISUAL ITEM of the same name - the caller would
            // then edit or delete the wrong element (issue #295).
            return null;
        }
        if (kind == Kind.ATTRIBUTE)
        {
            // The attributes / formCommands containments are kind-scoped by construction: nothing of
            // another kind can be found in them, so no extra check is needed (nor possible - the
            // AbstractFormAttribute / FormCommand EClasses carry no addressable item kind).
            return findFormAttribute(formModel, ref.name);
        }
        if (kind == Kind.COMMAND)
        {
            return findFormCommand(formModel, ref.name);
        }
        if (kind == Kind.PARAMETER)
        {
            // Kind-scoped by construction, like attributes and commands (issue #396).
            return findFormParameter(formModel, ref.name);
        }
        EObject item = findFormItem(formModel, ref.name);
        return FormMemberKinds.matchesKindToken(item, ref.kindToken) ? item : null;
    }

    /**
     * {@link #resolveFormMember} with the STRICT item lookup: an AMBIGUOUS name (several items bearing
     * it anywhere in the form-item tree) is rejected with a {@code RuntimeException} instead of
     * silently returning the first match. THE entry point for a write path that mutates the addressed
     * item structurally (a move, a button's command re-point) - it applies the same kind check, so
     * those paths cannot end up resolving by name alone (issue #343).
     *
     * @param formModel the tx-bound form content model
     * @param ref the parsed member reference
     * @return the resolved member, or {@code null} when none of that name AND kind exists
     */
    public static EObject resolveUniqueFormMember(EObject formModel, FormMemberRef ref)
    {
        Kind kind = FormKindTokens.kindForToken(ref.kindToken);
        if (kind == Kind.ATTRIBUTE)
        {
            return findFormAttribute(formModel, ref.name);
        }
        if (kind == Kind.COMMAND)
        {
            return findFormCommand(formModel, ref.name);
        }
        if (kind == Kind.PARAMETER)
        {
            return findFormParameter(formModel, ref.name);
        }
        EObject item = FormItemLookup.findUniqueItem(formModel, ref.name);
        return FormMemberKinds.matchesKindToken(item, ref.kindToken) ? item : null;
    }
}
