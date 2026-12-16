/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfAccounts;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCalculationTypes;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCharacteristicTypes;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter.ItemProps;

/** Checks owner-specific property restrictions and description limits. */
final class PredefinedOwnerRules
{
    /** Closes a quoted item name and leads into {@link #ownerLabel(EObject)} in an error message. */
    static final String ITEM_ON_OWNER = "' on "; //$NON-NLS-1$

    private PredefinedOwnerRules()
    {
    }

    /**
     * Owner GATE for every owner-specific property, run BEFORE any mutation (fail fast) - the same
     * discipline as {@link PredefinedCharacteristicType#applyValueType}: a property is parsed unconditionally by
     * {@link PredefinedProperties#parseProperties}, then rejected here with an actionable, owner-scoped error when it does
     * not apply to this owner (never silently dropped). {@code accountType}/{@code offBalance}/
     * {@code order}/{@code accountingFlags}/{@code extDimensionTypes} require a {@link ChartOfAccounts};
     * {@code base}/{@code displaced}/{@code leading}/{@code actionPeriodIsBase} require a
     * {@link ChartOfCalculationTypes}; {@code isFolder} is rejected for both new owners (no folder
     * concept) and {@code parent} for a {@link ChartOfCalculationTypes} (a FLAT model).
     *
     * @return {@code null} when every supplied property is legal for {@code owner}, else a ready error
     */
    static String rejectCrossOwnerProps(EObject owner, ItemProps props)
    {
        boolean coa = owner instanceof ChartOfAccounts;
        boolean coct = owner instanceof ChartOfCalculationTypes;
        if (!coa)
        {
            String err = firstCrossOwnerReject(owner, "ChartOfAccounts", //$NON-NLS-1$
                new String[] {"accountType", "offBalance", "order", "accountingFlags", "extDimensionTypes"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                new boolean[] {props.accountTypeSet, props.offBalanceSet, props.orderSet,
                    props.accountingFlagsSet, props.extDimensionTypesSet});
            if (err != null)
            {
                return err;
            }
        }
        if (!coct)
        {
            String err = firstCrossOwnerReject(owner, "ChartOfCalculationTypes", //$NON-NLS-1$
                new String[] {"base", "displaced", "leading", "actionPeriodIsBase"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                new boolean[] {props.baseSet, props.displacedSet, props.leadingSet,
                    props.actionPeriodIsBaseSet});
            if (err != null)
            {
                return err;
            }
        }
        return rejectUnsupportedHierarchy(owner, props, coa, coct);
    }

    private static String rejectUnsupportedHierarchy(EObject owner, ItemProps props, boolean coa, boolean coct)
    {
        if (props.isFolderSet && (coa || coct))
        {
            return "Property 'isFolder' is not supported for a " + ownerLabel(owner) //$NON-NLS-1$
                + " predefined item: this owner has no folder concept." //$NON-NLS-1$
                + (coa ? " Nest an account under an existing parent account with 'parent' instead." : ""); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (coct && props.parentName != null && !props.parentName.trim().isEmpty())
        {
            return "Property 'parent' is not supported for a " + ownerLabel(owner) //$NON-NLS-1$
                + " predefined item: a Chart of Calculation Types is FLAT (no folders, no nesting)."; //$NON-NLS-1$
        }
        return null;
    }

    /** Returns a cross-owner reject for the first set property in {@code names}, or {@code null}. */
    private static String firstCrossOwnerReject(EObject owner, String requiredOwner, String[] names,
        boolean[] set)
    {
        for (int i = 0; i < names.length; i++)
        {
            if (set[i])
            {
                return "Property '" + names[i] + "' applies only to a " + requiredOwner //$NON-NLS-1$ //$NON-NLS-2$
                    + " predefined item; " + ownerLabel(owner) + " does not support it."; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return null;
    }

    /**
     * The owner's {@code descriptionLength} (issue #296 addendum): {@code Catalog} and
     * {@code ChartOfCharacteristicTypes} both expose {@code getDescriptionLength()} (0 = unlimited,
     * the SAME convention {@code getCodeLength()} uses). {@code 0} (unlimited) for any owner this
     * writer does not yet author predefined items on.
     */
    private static int descriptionLengthOf(EObject owner)
    {
        if (owner instanceof Catalog)
        {
            return ((Catalog)owner).getDescriptionLength();
        }
        if (owner instanceof ChartOfCharacteristicTypes)
        {
            return ((ChartOfCharacteristicTypes)owner).getDescriptionLength();
        }
        if (owner instanceof ChartOfAccounts)
        {
            return ((ChartOfAccounts)owner).getDescriptionLength();
        }
        if (owner instanceof ChartOfCalculationTypes)
        {
            return ((ChartOfCalculationTypes)owner).getDescriptionLength();
        }
        return 0;
    }

    /**
     * Validates {@code description}'s length against {@code owner}'s {@code descriptionLength} - the
     * description-side counterpart of {@link PredefinedValueCode#apply}/{@link PredefinedCodes#applyCharacteristicTypesCode}'s
     * {@code codeLength} check: an over-long description is REJECTED with an actionable error, never
     * silently truncated (0 = unlimited, never rejects).
     *
     * @param owner the predefined item's owner
     * @param description the description text about to be stored (normally never {@code null} -
     *     {@code null} is tolerated defensively and always accepted)
     * @return {@code null} on success, or a ready, actionable error message
     */
    static String validateDescriptionLength(EObject owner, String description)
    {
        int limit = descriptionLengthOf(owner);
        if (description != null && limit > 0 && description.length() > limit)
        {
            return "'description' \"" + description + "\" (" + description.length() //$NON-NLS-1$ //$NON-NLS-2$
                + " char(s)) exceeds " + ownerLabel(owner) + "'s descriptionLength (" + limit + ")."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        return null;
    }

    /** A human-readable {@code Type.Name} label for {@code owner}, for error messages. */
    static String ownerLabel(EObject owner)
    {
        String type = owner.eClass().getName();
        String name = (owner instanceof MdObject) ? ((MdObject)owner).getName() : null;
        return (name != null && !name.isEmpty()) ? type + "." + name : type; //$NON-NLS-1$
    }
}
