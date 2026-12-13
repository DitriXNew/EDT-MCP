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
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Locates handler lists on the element and on its extension data. */
final class FormHandlerContainers
{
    private FormHandlerContainers()
    {
    }

    /** The form-model interface that declares {@code handlers} (Form, FormField, Table, every ext-info). */
    private static final String ECLASS_EVENT_HANDLER_CONTAINER = "EventHandlerContainer"; //$NON-NLS-1$

    /** Whether the object carries a {@code handlers} COLLECTION of its own. */
    static boolean holdsHandlerList(EObject object)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature(KEY_HANDLERS);
        return feature instanceof EReference && feature.isMany();
    }

    /**
     * Whether handlers can be bound around {@code element}: in its own list, or in its ext-info's. A
     * Group or a Decoration holds none itself; its events bind inside its ext-info (issue #651).
     */
    static boolean bindsHandlers(EObject element)
    {
        if (holdsHandlerList(element))
        {
            return true;
        }
        EObject ext = FormModelAccess.singleReference(element, FEATURE_EXT_INFO);
        return ext != null && holdsHandlerList(ext);
    }

    /**
     * Where {@link #bindsHandlers} said no: a declared handler container (element or ext-info) without
     * its list is the model's shape and raises; otherwise the caller's refusal stands.
     */
    static void raiseIfDeclaredHandlerContainer(EObject element)
    {
        EObject declared = declaresHandlers(element) ? element : null;
        EObject ext = declared == null ? FormModelAccess.singleReference(element, FEATURE_EXT_INFO) : null;
        if (ext != null && declaresHandlers(ext))
        {
            declared = ext;
        }
        if (declared != null)
        {
            throw FormModelAccess.modelLacks("The form model's " + declared.eClass().getName() + "." + KEY_HANDLERS //$NON-NLS-1$ //$NON-NLS-2$
                + " is not a handler list."); //$NON-NLS-1$
        }
    }

    /** Whether the form model declares {@code object}'s class a holder of {@code handlers}. */
    private static boolean declaresHandlers(EObject object)
    {
        return "Form".equals(object.eClass().getName()) //$NON-NLS-1$
            || FormMemberKinds.isOrInherits(object.eClass(), ECLASS_EVENT_HANDLER_CONTAINER);
    }

    /**
     * Every handler bound around {@code container}: its own list plus the other half of the
     * root/{@code extInfo} pair, whichever side was handed in.
     *
     * <p>One event has ONE binding, but the two lists are separate objects, so a lookup or a
     * duplicate check that reads only one of them answers about half the form. That is how a second
     * handler was appended to the root for an event already bound inside the extInfo (issue #592),
     * and why a binding EDT wrote there could not be addressed at all.</p>
     */
    static List<EObject> handlersAroundContainer(EObject container)
    {
        List<EObject> own = FormModelAccess.referenceList(container, KEY_HANDLERS);
        EObject sibling = null;
        EObject ext = FormModelAccess.singleReference(container, FEATURE_EXT_INFO);
        if (ext != null && holdsHandlerList(ext))
        {
            sibling = ext;
        }
        else
        {
            EObject parent = container.eContainer();
            if (parent != null && FormModelAccess.singleReference(parent, FEATURE_EXT_INFO) == container
                && holdsHandlerList(parent))
            {
                sibling = parent;
            }
        }
        if (sibling == null)
        {
            return own;
        }
        List<EObject> all = new ArrayList<>(own);
        all.addAll(FormModelAccess.referenceList(sibling, KEY_HANDLERS));
        return all;
    }
}
