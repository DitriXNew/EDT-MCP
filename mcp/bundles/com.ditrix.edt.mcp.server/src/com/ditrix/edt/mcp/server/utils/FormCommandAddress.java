/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils.MetadataTypeInfo;

/** Determines whether a qualified command name addresses this form, including nested owners. */
final class FormCommandAddress
{
    private static final String COMMON_FORM = MetadataTypeInfo.COMMON_FORM.getEnglishSingular();

    private FormCommandAddress()
    {
    }

    /**
     * The command Name when {@code parts} is {@code Form.Command.<Name>} or the full command FQN of
     * THIS form ({@code <Type>.<Object>.Form.<Form>.Command.<Name>}, {@code CommonForm.<Form>.Command.<Name>}
     * or the nested {@code ExternalDataSource.<E>.Table.<T>.Form.<F>.Command.<Name>} and its Cube /
     * DimensionTable variants, English or Russian tokens); otherwise {@code null}.
     */
    static String ownFormCommandName(EObject formModel, String[] parts)
    {
        if (parts.length == 3 && FormMemberAddress.isFormToken(parts[0]) && FormMemberAddress.isNestedKind(parts[1], "Command")) //$NON-NLS-1$
        {
            return parts[2];
        }
        FormAddress named = formCommandAddress(parts);
        if (named == null)
        {
            return null;
        }
        String[] own = ownFormAddress(formModel);
        String[] given = canonicalFormAddress(named);
        if (own == null || own.length != given.length)
        {
            return null;
        }
        // Tokens are canonical English on both sides; Names compare case-insensitively.
        for (int i = 0; i < own.length; i++)
        {
            if (!own[i].equalsIgnoreCase(given[i]))
            {
                return null;
            }
        }
        return parts[parts.length - 1];
    }

    /**
     * The form address of {@code <form address>.Command.<Name>} (parsed by the shared
     * {@link FormAddress}), or {@code null} when {@code parts} is not shaped like a form-command FQN.
     */
    static FormAddress formCommandAddress(String[] parts)
    {
        if (parts.length < 4 || !FormMemberAddress.isNestedKind(parts[parts.length - 2], "Command")) //$NON-NLS-1$
        {
            return null;
        }
        // Parse only the form-address part: FormAddress splits without keeping trailing empty segments,
        // so a command FQN ending in a dot must not shift the segment count.
        FormAddress address = FormAddress.ofPrefix(
            String.join(".", Arrays.copyOf(parts, parts.length - 2)), 0); //$NON-NLS-1$
        return address != null && address.partCount == parts.length - 2 ? address : null;
    }

    /**
     * {@code [Type, Name, ..., FormName]} of a parsed address with canonical English structure tokens:
     * {@code [Catalog, Products, F]}, {@code [CommonForm, F]} or the nested owner chain plus the form
     * name ({@code [ExternalDataSource, E, Table, T, F]}).
     */
    private static String[] canonicalFormAddress(FormAddress address)
    {
        if (!address.isOwned())
        {
            return new String[] {COMMON_FORM, address.formName};
        }
        List<String> owner = address.ownerParts;
        String[] result = new String[owner.size() + 1];
        for (int i = 0; i < owner.size(); i++)
        {
            String token = owner.get(i);
            if (i % 2 == 1)
            {
                result[i] = token;
            }
            else if (i == 0)
            {
                result[i] = MetadataTypeUtils.toEnglishSingular(token);
            }
            else
            {
                MetadataTypeUtils.NestedKindInfo info = MetadataTypeUtils.resolveNestedKind(token.trim());
                result[i] = info != null ? info.getEnglish() : token;
            }
        }
        result[owner.size()] = address.formName;
        return result;
    }

    /**
     * The identity of the form being edited as {@code [OwnerEnglishType, OwnerName, FormName]},
     * {@code [CommonForm, FormName]} or, for a form of an external data source Table / Cube /
     * DimensionTable, the full owner chain plus the form name
     * ({@code [ExternalDataSource, E, Table, T, FormName]}); read from the content form's
     * {@code mdForm} link (or its container); {@code null} when it cannot be determined.
     */
    static String[] ownFormAddress(EObject formModel)
    {
        EObject mdForm = FormModelAccess.singleReference(formModel, FEATURE_MD_FORM);
        if (mdForm == null)
        {
            mdForm = formModel.eContainer();
        }
        String formName = nonEmptyName(mdForm);
        if (formName == null)
        {
            return null; // NOSONAR null = own address cannot be determined, callers say so
        }
        if (COMMON_FORM.equals(mdForm.eClass().getName()))
        {
            // A top-level form: its container (the Configuration) is not an owner object.
            return new String[] {COMMON_FORM, formName};
        }
        EObject owner = mdForm.eContainer();
        String ownerName = nonEmptyName(owner);
        if (ownerName == null)
        {
            return null; // NOSONAR null = own address cannot be determined, callers say so
        }
        String nestedKind = FormGenerationSupport.nestedOwnerKind(owner);
        if (nestedKind == null)
        {
            return new String[] {owner.eClass().getName(), ownerName, formName};
        }
        return nestedOwnFormAddress(owner, nestedKind, ownerName, formName);
    }

    /** The own address of a form owned by an external data source Table / Cube / DimensionTable. */
    private static String[] nestedOwnFormAddress(EObject owner, String kind, String ownerName, String formName)
    {
        // Tables, Cubes and DimensionTables are top objects of their own .mdo: the owner chain is the
        // parentDataSource / parentCube reference, not containment.
        EObject parent = FormModelAccess.singleReference(owner, "DimensionTable".equals(kind) ? "parentCube" : "parentDataSource"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        List<String> chain = new ArrayList<>();
        if ("DimensionTable".equals(kind)) //$NON-NLS-1$
        {
            String cubeName = parentName(parent, "Cube"); //$NON-NLS-1$
            if (cubeName == null)
            {
                return null; // NOSONAR null = own address cannot be determined, callers say so
            }
            chain.add("Cube"); //$NON-NLS-1$
            chain.add(cubeName);
            parent = FormModelAccess.singleReference(parent, "parentDataSource"); //$NON-NLS-1$
        }
        String edsName = parentName(parent, "ExternalDataSource"); //$NON-NLS-1$
        if (edsName == null)
        {
            return null; // NOSONAR null = own address cannot be determined, callers say so
        }
        List<String> result = new ArrayList<>();
        result.add("ExternalDataSource"); //$NON-NLS-1$
        result.add(edsName);
        result.addAll(chain);
        result.add(kind);
        result.add(ownerName);
        result.add(formName);
        return result.toArray(new String[0]);
    }

    private static String parentName(EObject parent, String kind)
    {
        if (parent == null || !kind.equals(parent.eClass().getName()))
        {
            return null;
        }
        return nonEmptyName(parent);
    }

    private static String nonEmptyName(EObject object)
    {
        String name = object == null ? null : FormModelValues.stringFeature(object, FEATURE_NAME);
        return name == null || name.isEmpty() ? null : name;
    }
}
