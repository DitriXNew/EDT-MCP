/**
 * Copyright (c) 2025 DitriX
 */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelValidator.*;
import static com.ditrix.edt.mcp.server.utils.FormValidationValues.*;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;

/** Event publication and handler binding validation for the form and its items. */
final class FormModelHandlerChecks
{
    private FormModelHandlerChecks() { }

    private static final String FEATURE_EVENT = "event"; //$NON-NLS-1$
    private static final String FEATURE_CALL_TYPE = "callType"; //$NON-NLS-1$
    private static final String CALL_TYPE_CHANGE_AND_VALIDATE = "ChangeAndValidate"; //$NON-NLS-1$
    private static final String ECLASS_EVENT_HANDLER_EXTENSION = "EventHandlerExtension"; //$NON-NLS-1$

    // --- handlers ------------------------------------------------------------------------------

    /**
     * A binding names an event and a BSL procedure. Either half missing leaves a handler the
     * platform lists but cannot call; two bindings on one event leave it unable to say which.
     */
    static void checkHandlers(EObject formModel, List<EObject> items,
        EventPublication publication, List<Finding> findings)
    {
        checkOwnerHandlers(formModel, FORM_PATH, publication, findings);
        for (EObject item : items)
        {
            checkOwnerHandlers(item, FormValidationTree.pathOf(item), publication, findings);
        }
    }

    /**
     * One handler OWNER: the list it carries itself, and the one on its ext-info. The published
     * events are asked for the OWNER and never for the ext-info container, because the platform
     * publishes the UNION of an element's base type and its ext type - judging an ext-info's
     * handlers by the ext type alone would call an ordinary binding foreign. Asked once, and only
     * when there is a handler to judge: resolving it walks the platform type payload.
     */
    private static void checkOwnerHandlers(EObject owner, String path, EventPublication publication,
        List<Finding> findings)
    {
        EObject extInfo = single(owner, FEATURE_EXT_INFO);
        boolean extInfoHasHandlers = extInfo != null && !list(extInfo, FEATURE_HANDLERS).isEmpty();
        if (list(owner, FEATURE_HANDLERS).isEmpty() && !extInfoHasHandlers)
        {
            return;
        }
        List<String> published = publication.publishedBy(owner);
        // ONE binding namespace across both lists, the way FormHandlerContainers.handlersAroundContainer
        // reads them when it refuses a duplicate: a fresh set per list would miss the duplicate that
        // spans them, which is exactly the one no single list can show.
        Set<String> seen = new HashSet<>();
        checkHandlerList(owner, path, published, seen, findings);
        if (extInfo != null)
        {
            checkHandlerList(extInfo, path, published, seen, findings);
        }
    }

    private static void checkHandlerList(EObject container, String path, List<String> published,
        Set<String> seen, List<Finding> findings)
    {
        for (EObject handler : list(container, FEATURE_HANDLERS))
        {
            String procedure = nameOf(handler);
            EObject event = single(handler, FEATURE_EVENT);
            String eventName = event == null ? "" : eventLabel(event); //$NON-NLS-1$
            boolean isExtension = ECLASS_EVENT_HANDLER_EXTENSION.equals(handler.eClass().getName());
            String callType = isExtension ? enumName(value(handler, FEATURE_CALL_TYPE)) : ""; //$NON-NLS-1$
            if (!checkEvent(procedure, event, eventName, path, published, findings))
            {
                continue;
            }
            if (isExtension)
            {
                checkCallType(callType, eventName, path, findings);
            }
            // One base handler per event; an extension COEXISTS with it and with other call types,
            // so the key is the event plus the call type - the same rule the writer enforces.
            if (!seen.add(eventName.toLowerCase(Locale.ROOT) + "/" + callType)) //$NON-NLS-1$
            {
                findings.add(new Finding(SEVERITY_ERROR, CODE_DUPLICATE_HANDLER_BINDING, path,
                    "'" + eventName + "' is bound twice" //$NON-NLS-1$ //$NON-NLS-2$
                        + (callType.isEmpty() ? "" : " with call type '" + callType + "'") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        + "; the platform cannot say which binding to call.")); //$NON-NLS-1$
            }
        }
    }

    private static boolean checkEvent(String procedure, EObject event, String eventName, String path,
        List<String> published, List<Finding> findings)
    {
        if (procedure.isEmpty())
        {
            findings.add(new Finding(SEVERITY_ERROR, CODE_EMPTY_HANDLER_NAME, path,
                "The handler for '" + (eventName.isEmpty() ? "(unknown event)" : eventName) //$NON-NLS-1$ //$NON-NLS-2$
                    + "' names no BSL procedure.")); //$NON-NLS-1$
        }
        if (event == null || event.eIsProxy())
        {
            findings.add(new Finding(SEVERITY_ERROR, CODE_UNRESOLVED_EVENT_REFERENCE, path,
                "The handler '" + (procedure.isEmpty() ? "(unnamed)" : procedure) //$NON-NLS-1$ //$NON-NLS-2$
                    + "' points at no event: the reference is empty or no longer resolves.")); //$NON-NLS-1$
            return false;
        }
        // The published names are the ENGLISH ones, so an event that answers only in Russian
        // is not judged here: an unmatched name would then mean nothing.
        String englishEvent = nameOf(event);
        if (!published.isEmpty() && !englishEvent.isEmpty()
            && !containsIgnoreCase(published, englishEvent))
        {
            findings.add(new Finding(SEVERITY_ERROR, CODE_FOREIGN_EVENT_REFERENCE, path,
                "The event '" + eventName //$NON-NLS-1$
                    + "' is published by another type, not by this element.")); //$NON-NLS-1$
        }
        return true;
    }

    private static void checkCallType(String callType, String eventName, String path, List<Finding> findings)
    {
        if (callType.isEmpty())
        {
            findings.add(new Finding(SEVERITY_ERROR, CODE_EXTENSION_HANDLER_WITHOUT_CALL_TYPE, path,
                "The extension handler for '" + eventName + "' has no call type, so it does not " //$NON-NLS-1$ //$NON-NLS-2$
                    + "say how it intercepts the base event. Set Before, After or Instead.")); //$NON-NLS-1$
        }
        // A form EVENT takes any call type except the method-only one, so a non-empty value is
        // not the same as a valid one - this is the value the writer itself refuses.
        else if (CALL_TYPE_CHANGE_AND_VALIDATE.equalsIgnoreCase(callType))
        {
            findings.add(new Finding(SEVERITY_ERROR, CODE_INVALID_EXTENSION_CALL_TYPE, path,
                "The extension handler for '" + eventName + "' uses call type '" + callType //$NON-NLS-1$ //$NON-NLS-2$
                    + "', which intercepts a METHOD, not an event. Use Before, After or Instead.")); //$NON-NLS-1$
        }
    }

    private static boolean containsIgnoreCase(List<String> values, String wanted)
    {
        for (String value : values)
        {
            if (wanted.equalsIgnoreCase(value))
            {
                return true;
            }
        }
        return false;
    }
}
