/**
 * Copyright (c) 2025 DitriX
 */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelValidator.*;
import static com.ditrix.edt.mcp.server.utils.FormValidationValues.*;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;

/** Persisted form traversal and addressing for structural checks. */
final class FormValidationTree
{
    private FormValidationTree() { }

    private static final String ECLASS_FORM_ITEM = "FormItem"; //$NON-NLS-1$
    private static final String ECLASS_ADDITION = "Addition"; //$NON-NLS-1$
    private static final String ECLASS_FORM_COMMAND = "FormCommand"; //$NON-NLS-1$
    private static final String ECLASS_ADDITIONAL_COLUMNS = "FormAttributeAdditionalColumns"; //$NON-NLS-1$

    // --- shared reading ------------------------------------------------------------------------

    /**
     * Every PERSISTED item of the form, in walk order - judged by the metamodel, not by whether the
     * item has a public address token: an {@code Addition} has none and still carries an id and a
     * type-specific ext-info.
     */
    static List<EObject> itemTree(EObject formModel)
    {
        List<EObject> items = new ArrayList<>();
        for (EObject descendant : PersistedContents.descendants(formModel))
        {
            if (isFormItem(descendant.eClass()))
            {
                items.add(descendant);
            }
        }
        return items;
    }

    private static boolean isFormItem(EClass eClass)
    {
        return FormMemberKinds.isOrInherits(eClass, ECLASS_FORM_ITEM);
    }

    static boolean isAddition(EObject element)
    {
        return ECLASS_ADDITION.equals(element.eClass().getName());
    }

    /** The additional-columns groups of an attribute - each carries a {@code columns} list of its own. */
    static List<EObject> additionalColumnGroups(EObject attribute)
    {
        List<EObject> groups = new ArrayList<>();
        for (EObject child : PersistedContents.of(attribute))
        {
            if (ECLASS_ADDITIONAL_COLUMNS.equals(child.eClass().getName()))
            {
                groups.add(child);
            }
        }
        return groups;
    }

    /**
     * The names a data path may START with: the form's own ATTRIBUTES, and only those. Nothing binds
     * to a parameter by data path (see {@code FormMemberLookup.isFormParameter}, issue #396) - and
     * across a real configuration's 3918 forms that carry parameters, not one data path is rooted at
     * one.
     */
    static Set<String> dataPathRoots(EObject formModel)
    {
        Set<String> roots = new LinkedHashSet<>();
        for (EObject attribute : list(formModel, FEATURE_ATTRIBUTES))
        {
            roots.add(nameOf(attribute).toLowerCase(Locale.ROOT));
        }
        return roots;
    }

    /** {@code Kind.Name}, the address every other form tool accepts. */
    static String pathOf(EObject element)
    {
        String name = nameOf(element);
        FormElementWriter.Kind kind = FormMemberKinds.addressableKind(element);
        List<String> tokens = kind == null ? List.of() : FormKindTokens.tokensForKind(kind);
        // The tokens are matched case-insensitively and stored lower-case; an ADDRESS is written
        // capitalized. An item with no public token (an Addition) is named by its class instead.
        String token = tokens.isEmpty() ? element.eClass().getName() : capitalize(tokens.get(0));
        return token + "." + (name.isEmpty() ? "(unnamed)" : name); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String capitalize(String token)
    {
        return token.isEmpty() ? token
            : Character.toUpperCase(token.charAt(0)) + token.substring(1);
    }

    /**
     * Whether a BUTTON's command binding cannot resolve in this form. The binding PERSISTS as a name
     * path ({@code Form.Command.X}) that is re-resolved on load, so the question is the one the
     * resolver asks - is a form command of that NAME here - not which object a live session happens
     * to point at. Removing a command does NOT turn the buttons' reference into a proxy, so the
     * proxy test alone misses the in-transaction removal this engine is meant to catch.
     *
     * <p>Deliberately NOT used for an event: events are published by the platform TYPE, not by the
     * form, so "not inside the form" is their ordinary state and would flag every binding.</p>
     */
    static boolean isUnreachable(EObject target, EObject formModel)
    {
        if (target.eIsProxy())
        {
            return true;
        }
        // A STANDARD command is outside the claim: whether a given one belongs to the set this
        // form (or an item in it) publishes is NOT decidable from containment. An adopted form
        // legitimately keeps one rooted in its linked base form, an inferred one may be rooted
        // nowhere, and a detached ancestor still answers eContainer() - a containment rule reads
        // each of those as the wrong answer, so this says nothing rather than guessing.
        if (!ECLASS_FORM_COMMAND.equals(target.eClass().getName()))
        {
            return false;
        }
        // A form command resolves by NAME against THIS form's list - that is what the resolver looks
        // up first and what the file re-resolves on load, so a surviving command of the same name
        // keeps the binding valid even when the reference itself went stale.
        String wanted = nameOf(target);
        if (wanted.isEmpty())
        {
            return true;
        }
        for (EObject candidate : list(formModel, FEATURE_FORM_COMMANDS))
        {
            if (wanted.equalsIgnoreCase(nameOf(candidate)))
            {
                return false;
            }
        }
        return true;
    }
}
