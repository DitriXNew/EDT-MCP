/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.ExtInfoRequirement;
import static com.ditrix.edt.mcp.server.utils.FormElementWriter.FormMemberRef;
import static com.ditrix.edt.mcp.server.utils.FormElementWriter.Kind;
import static com.ditrix.edt.mcp.server.utils.FormEventCatalog.AvailableEvent;
import static com.ditrix.edt.mcp.server.utils.FormEventCatalog.EventUnion;
import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.List;
import java.util.Objects;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.platform.version.Version;

/** Selects an event and its publishing container before creating a binding. */
public final class FormHandlerWriter
{
    private FormHandlerWriter()
    {
    }

    /**
     * The handler to bind: the event name, the BSL procedure name ({@code null}/blank: the event name) and the
     * extension call type ({@code null}/blank: a base handler; otherwise Before | After | Instead).
     */
    public record HandlerSpec(String eventName, String procName, String callType)
    {
    }

    /**
     * Convenience overload binding a BASE event {@code Handler} (no call type). Equivalent to
     * {@link #createHandler(EObject, String, String, Version, String, String, String[])} with a
     * {@code null} call type. Preserved for the existing callers/tests that bind plain handlers.
     */
    public static String createHandler(EObject container, String eventName, String procName,
        Version version, String langCode, String[] createdKind)
    {
        return createHandler(container, eventName, procName, version, langCode, null, createdKind);
    }

    /**
     * {@link #createHandler(EObject, HandlerSpec, Version, String, String[], String)} for a
     * caller that does not know the handler's FQN: a refused duplicate then names "this same handler
     * FQN" as the address of the route that changes the existing binding.
     */
    public static String createHandler(EObject container, String eventName, String procName, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        Version version, String langCode, String callType, String[] createdKind)
    {
        return createHandler(container, new HandlerSpec(eventName, procName, callType), version, langCode,
            createdKind, null);
    }

    /**
     * Binds an event {@code Handler} to {@code container} (the form itself or a form item): resolves
     * the requested {@code handler.eventName()} against the element's AVAILABLE events; on no match returns an
     * error LISTING the available events localized to {@code langCode} (the user-required advisory).
     * The {@code handler.procName()} is the BSL handler procedure name (defaults to the event name when blank).
     *
     * <p>When {@code handler.callType()} is non-blank this binds an EXTENSION handler ({@code
     * form:EventHandlerExtension} with a {@code <callType>}) instead of a base {@code EventHandler} -
     * how a configuration EXTENSION intercepts a base element's event Before / After / Instead (the 1C
     * UI label "Instead" / "Вместо" is the EMF enum literal {@code Override}). The extension handler
     * COEXISTS with the base element's own handler for the same event (the point of interception); only
     * another extension handler with the SAME call type is a duplicate. {@code ChangeAndValidate} is a
     * method-only call type and is rejected for a form event. A blank {@code callType} reproduces the
     * base-handler behavior exactly (one handler per event).
     *
     * <p>A refused DUPLICATE (a command's existing action, an event already bound) names what is bound
     * and the route that changes it on {@code handlerFqn} - the address the caller sent - so the caller
     * does not have to discover the binding before it can change it (issue #628).</p>
     *
     * <p>This writes only the {@code .form} model; the BSL handler procedure itself (like the base
     * path) is left to {@code write_module_source}.
     *
     * @param handler the event, the procedure and the call type ({@code null}/blank for a base handler;
     *     otherwise Before | After | Instead)
     * @param version the platform version (to resolve the element's platform Type and its events)
     * @param handlerFqn the handler FQN the caller addressed, or {@code null} when unknown (a duplicate
     *     then names "this same handler FQN")
     * @return {@code null} on success, or a human-readable error message
     */
    public static String createHandler(EObject container, HandlerSpec handler, Version version, String langCode,
        String[] createdKind, String handlerFqn)
    {
        String eventName = handler.eventName();
        String callType = handler.callType();
        final boolean extension = callType != null && !callType.trim().isEmpty();
        if (ECLASS_FORM_COMMAND.equals(container.eClass().getName()))
        {
            if (extension)
            {
                return "Call-type interception is not supported for a form command action; " //$NON-NLS-1$
                    + "callType applies to a form ITEM event."; //$NON-NLS-1$
            }
            return FormCommandAction.createCommandAction(container, eventName, handler.procName(), createdKind,
                handlerFqn);
        }
        String error = handlerContainerError(container);
        if (error != null)
        {
            return error;
        }
        EventUnion union = FormEventCatalog.availableEvents(container, version);
        List<AvailableEvent> events = union.events();
        boolean wholeUnion = complete(container, union);
        if (events.isEmpty())
        {
            if (!wholeUnion)
            {
                throw FormModelAccess.modelLacks("Could not resolve the available events for this form element."); //$NON-NLS-1$
            }
            // Every type resolved and none publishes an event: the caller picked an element without any.
            return "The form element '" + container.eClass().getName() //$NON-NLS-1$
                + "' publishes no events, so no handler can be bound to it."; //$NON-NLS-1$
        }
        AvailableEvent matched = findEvent(events, eventName);
        if (matched == null)
        {
            return invalidEvent(container, events, wholeUnion, eventName, langCode);
        }
        // The binding goes where the event is published from: the element, or its extInfo when that
        // is the handler container (a record form's write/read events, #592).
        EStructuralFeature ownerHandlersFeat =
            matched.owner.eClass().getEStructuralFeature(KEY_HANDLERS);
        return FormEventHandlerBinding.bindEventHandler(matched.owner, ownerHandlersFeat, matched.event, handler,
            createdKind, handlerFqn);
    }

    private static String handlerContainerError(EObject container)
    {
        // A form ROOT always holds handlers, so there the missing list is the model's shape.
        if ("Form".equals(container.eClass().getName()) && !FormHandlerContainers.holdsHandlerList(container)) //$NON-NLS-1$
        {
            throw FormModelAccess.modelLacks("The form model's Form." + KEY_HANDLERS + " is not a handler list."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!FormHandlerContainers.bindsHandlers(container))
        {
            FormHandlerContainers.raiseIfDeclaredHandlerContainer(container);
            return "The form element '" + container.eClass().getName() //$NON-NLS-1$
                + "' cannot hold event handlers."; //$NON-NLS-1$
        }
        return null;
    }

    private static boolean complete(EObject container, EventUnion union)
    {
        // A negative answer is the caller's only when the union is whole: every mapped type resolved
        // and the element carries the ext-info its kind requires (an unreadable requirement is no proof).
        ExtInfoRequirement required = FormPairingRules.extInfoRequirement(container);
        EObject ext = FormModelAccess.singleReference(container, FEATURE_EXT_INFO);
        boolean extInfoMismatch = required.readable()
            && !Objects.equals(required.classifier(), ext == null ? null : ext.eClass().getName());
        return union.complete() && !extInfoMismatch;
    }

    private static AvailableEvent findEvent(List<AvailableEvent> events, String eventName)
    {
        for (AvailableEvent candidate : events)
        {
            if (eventName.equalsIgnoreCase(FormEventCatalog.eventNameOf(candidate.event, false))
                || eventName.equalsIgnoreCase(FormEventCatalog.eventNameOf(candidate.event, true)))
            {
                return candidate;
            }
        }
        return null;
    }

    private static String invalidEvent(EObject container, List<AvailableEvent> events, boolean wholeUnion,
        String eventName, String langCode)
    {
        if (!wholeUnion)
        {
            // The event may be published by the half that did not resolve: not the caller's fault.
            throw FormModelAccess.modelLacks("Could not resolve every available event for this form element, so '" //$NON-NLS-1$
                + eventName + "' cannot be judged."); //$NON-NLS-1$
        }
        boolean ru = "ru".equals(langCode); //$NON-NLS-1$
        StringBuilder sb = new StringBuilder();
        for (AvailableEvent candidate : events)
        {
            EObject ev = candidate.event;
            String n = FormEventCatalog.eventNameOf(ev, ru);
            if (n == null || n.isEmpty())
            {
                n = FormEventCatalog.eventNameOf(ev, !ru);
            }
            if (n != null && !n.isEmpty())
            {
                if (sb.length() > 0)
                {
                    sb.append(", "); //$NON-NLS-1$
                }
                sb.append(n);
            }
        }
        return ERR_EVENT_PREFIX + eventName + "' is not valid for " + container.eClass().getName() //$NON-NLS-1$
            + ". Available events: " + sb; //$NON-NLS-1$
    }

    /**
     * Resolves the element an ITEM-LEVEL handler FQN attaches to on the tx-bound form model: the named
     * form COMMAND for a {@code Command} kind token ({@code ...Command.X.Handler.Action}), the named
     * form ITEM otherwise; the form root for a form-level ref. Returns {@code null} when the named
     * owner does not exist.
     *
     * <p>The OWNER's kind is part of the resolution, exactly as it is for the leaf in
     * {@link FormMemberLookup#resolveFormMember}: the item lookup goes by NAME, so an owner of a foreign kind
     * ({@code Button.} for a FIELD) or a misspelt one ({@code Fielld.}) would otherwise bind, rebind
     * or delete the handler on the element that merely bears the name (issue #343).</p>
     */
    public static EObject resolveHandlerContainer(EObject formModel, FormMemberRef ref)
    {
        if (!ref.isItemLevel())
        {
            return formModel;
        }
        if (FormKindTokens.kindForToken(ref.itemKindToken) == Kind.COMMAND)
        {
            return FormMemberLookup.findFormCommand(formModel, ref.itemName);
        }
        EObject item = FormMemberLookup.findFormItem(formModel, ref.itemName);
        return FormMemberKinds.matchesKindToken(item, ref.itemKindToken) ? item : null;
    }
}
