/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import org.eclipse.emf.ecore.EObject;

/** Explains duplicate event handlers and how to address the existing binding. */
final class FormHandlerRefusals
{
    private FormHandlerRefusals()
    {
    }

    /**
     * The refusal for a second plain binding of an element / form event (issue #628): it names the
     * procedure the event is already bound to and the route that changes it on {@code handlerFqn} -
     * modify_metadata with a {@code procedure} property rebinds it, delete_metadata removes it.
     *
     * <p>Both routes resolve a handler FQN to the FIRST binding of its event around the element
     * ({@link FormEventBinding#findFormHandler}), interception handlers included. The route is therefore named only
     * when that first binding IS this handler; when an extension's interception of the same event
     * comes first, the route would change the wrong binding, so only the procedure is named.</p>
     *
     * @param container the handler-list owner the binding was attempted on (the element or its
     *     ext-info)
     * @param existing the base handler already bound to the event
     * @param eventName the event leaf the caller addressed
     * @param handlerFqn the handler FQN the caller sent, or {@code null}
     * @return the refusal text
     */
    static String eventHandlerExistsRefusal(EObject container, EObject existing, String eventName,
        String handlerFqn)
    {
        String bound = "An event handler for '" + eventName + "' already exists on this element: it is " //$NON-NLS-1$ //$NON-NLS-2$
            + "bound to " + boundProcedurePhrase(FormModelValues.stringFeature(existing, FEATURE_NAME)); //$NON-NLS-1$
        if (FormEventBinding.findFormHandler(handlerAddressOwner(container), eventName) != existing)
        {
            return bound + "."; //$NON-NLS-1$
        }
        return bound + ". create_metadata binds only an event the element does not handle yet - to " //$NON-NLS-1$
            + "bind the event to another procedure, call modify_metadata on " //$NON-NLS-1$
            + handlerRouteAddress(handlerFqn) + " with a 'procedure' property; to remove the binding, " //$NON-NLS-1$
            + "call delete_metadata on it."; //$NON-NLS-1$
    }

    /**
     * The element a handler FQN names when the binding list is {@code container}: the container
     * itself, or - for a list held inside an ext-info (issues #592, #651) - the element that ext-info
     * belongs to, which is what {@link FormHandlerWriter#resolveHandlerContainer} hands the rebind and delete paths.
     */
    private static EObject handlerAddressOwner(EObject container)
    {
        EObject parent = container.eContainer();
        return parent != null && FormModelAccess.singleReference(parent, FEATURE_EXT_INFO) == container ? parent
            : container;
    }

    /** The route's address in a duplicate refusal: the FQN the caller sent, or a pointer back to it. */
    static String handlerRouteAddress(String handlerFqn)
    {
        return handlerFqn == null || handlerFqn.isBlank() ? "this same handler FQN" //$NON-NLS-1$
            : "'" + handlerFqn + "'"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** What a binding is bound to: "procedure 'P'", or the plain fact that it names no procedure. */
    static String boundProcedurePhrase(String procedure)
    {
        return procedure == null || procedure.isEmpty() ? "a handler with no procedure name" //$NON-NLS-1$
            : "procedure '" + procedure + "'"; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
