/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

/** Enumerates action and event procedures bound to a form member. */
public final class FormHandlerSummary
{
    private FormHandlerSummary()
    {
    }

    /**
     * The event handlers bound to a form element, read-only: for a form command the procedures of its Action (a single handler or an extension's handlers list), for every
     * other element the handlers of its own list and of its ext-info's. Call on the tx-bound form model.
     *
     * @param element the form item or command, may be {@code null}
     * @return the bindings as {@code {event, procedure}} pairs (the first spelling of the event, the procedure
     *         name); empty when there are none or the element binds no handlers
     */
    public static List<String[]> boundHandlers(EObject element)
    {
        List<String[]> bound = new ArrayList<>();
        if (element == null)
        {
            return bound;
        }
        if (ECLASS_FORM_COMMAND.equals(element.eClass().getName()))
        {
            return commandHandlers(element, bound);
        }
        List<EObject> holders = new ArrayList<>();
        holders.add(element);
        EObject ext = FormModelAccess.singleReference(element, FEATURE_EXT_INFO);
        if (ext != null)
        {
            holders.add(ext);
        }
        for (EObject holder : holders)
        {
            if (!FormHandlerContainers.holdsHandlerList(holder))
            {
                continue;
            }
            collectEvents(holder, bound);
        }
        return bound;
    }

    private static List<String[]> commandHandlers(EObject element, List<String[]> bound)
    {
        // Both action shapes: a single handler, or an extension's handlers list.
        for (String procedure : FormStructureReader.actionHandlerNames(element))
        {
            if (procedure != null && !procedure.isEmpty())
            {
                bound.add(new String[] { COMMAND_ACTION_EVENT, procedure });
            }
        }
        return bound;
    }

    private static void collectEvents(EObject holder, List<String[]> bound)
    {
        for (EObject handler : FormModelAccess.referenceList(holder, KEY_HANDLERS))
        {
            List<String> spellings = FormEventBinding.eventSpellings(FormModelAccess.singleReference(handler, FEATURE_EVENT));
            String procedure = FormModelValues.stringFeature(handler, FEATURE_NAME);
            if (procedure != null && !procedure.isEmpty())
            {
                bound.add(new String[] { spellings.isEmpty() ? "" : spellings.get(0), procedure }); //$NON-NLS-1$
            }
        }
    }
}
