/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;

import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Composition;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.TypePlan;

/** Describes preserved, added and removed types for the caller. */
final class AdoptedTypeNotes
{
    private AdoptedTypeNotes()
    {
    }

    // ================================ the messages ================================

    static String typeNote(TypePlan plan, Composition composition)
    {
        if (!composition.changed)
        {
            return "'" + plan.feature.getName() + "' of " + plan.fqn + " unchanged: its type extension already holds what the call asks for" //$NON-NLS-1$ //$NON-NLS-2$
                + typeDetails(plan.requestedBase, plan.requestedKept);
        }
        StringBuilder note = new StringBuilder(plan.fqn)
            .append(plan.feature == AdoptedPropertyRouter.COMMAND_PARAMETER_TYPE
                ? " is adopted, so its commandParameterType is written to commandParameterTypeExtension"
                : " is adopted, so its type is written to the type extension")
            .append(" in its extension block: added (Extended): ") //$NON-NLS-1$
            .append(listOrNothing(composition.added));
        if (!composition.stillExtended.isEmpty())
        {
            note.append("; still Extended: ").append(String.join(", ", composition.stillExtended)); //$NON-NLS-1$ //$NON-NLS-2$
        }
        note.append(typeDetails(plan.requestedBase, plan.requestedKept));
        if (!composition.removed.isEmpty())
        {
            note.append("; earlier additions removed: ").append(String.join(", ", composition.removed)); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return note.append(". get_metadata_details shows stored types and their states") //$NON-NLS-1$
            .toString();
    }

    static String typeDetails(List<String> requestedBase, List<String> requestedKept)
    {
        String details = ""; //$NON-NLS-1$
        if (!requestedBase.isEmpty())
        {
            details += "; already base types, left as they stand: " + String.join(", ", requestedBase); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!requestedKept.isEmpty())
        {
            details += "; still checked by the extension: " + String.join(", ", requestedKept); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return details;
    }

    static String listOrNothing(List<String> names)
    {
        return names.isEmpty() ? "nothing" : String.join(", ", names); //$NON-NLS-1$ //$NON-NLS-2$
    }

    static String listOrNone(List<String> names)
    {
        return names.isEmpty() ? "(none)" : String.join(", ", names); //$NON-NLS-1$ //$NON-NLS-2$
    }

    static String quoted(List<String> names)
    {
        return "'" + String.join("', '", names) + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }
}
