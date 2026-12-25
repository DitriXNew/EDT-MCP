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

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Looks up and rebinds existing handlers using either spelling of the published event. */
public final class FormEventBinding
{
    private FormEventBinding()
    {
    }

    /**
     * Finds the event handler bound to {@code eventName} (English or Russian, case-insensitive) on
     * {@code container} (the form root or a form item), or {@code null}. Used to delete a handler by
     * the event its FQN names. Call on the tx-bound form model.
     */
    public static EObject findFormHandler(EObject container, String eventName)
    {
        if (ECLASS_FORM_COMMAND.equals(container.eClass().getName()))
        {
            // A command's single handler slot: its contained action (removing it clears the binding).
            if (!FormCommandAction.isActionToken(eventName))
            {
                return null;
            }
            return FormModelAccess.singleReference(container, FEATURE_ACTION);
        }
        List<EObject> handlers = findFormHandlers(container, eventName);
        return handlers.isEmpty() ? null : handlers.get(0);
    }

    /**
     * Every handler bound to {@code eventName} (either spelling) on the form root or a form item: an
     * extension form can hold several for one event. Empty for a form command, whose Action is no event.
     */
    static List<EObject> findFormHandlers(EObject container, String eventName)
    {
        List<EObject> found = new ArrayList<>();
        if (!FormHandlerContainers.bindsHandlers(container))
        {
            return found;
        }
        EStructuralFeature evFeat = eventFeature(container);
        for (EObject handler : FormHandlerContainers.handlersAroundContainer(container))
        {
            Object ev = evFeat != null ? handler.eGet(evFeat) : null;
            if (ev instanceof EObject
                && (eventName.equalsIgnoreCase(FormModelValues.stringFeature((EObject)ev, FEATURE_NAME))
                    || eventName.equalsIgnoreCase(FormModelValues.stringFeature((EObject)ev, FEATURE_NAME_RU))))
            {
                found.add(handler);
            }
        }
        return found;
    }

    private static EStructuralFeature eventFeature(EObject container)
    {
        EObject listOwner = FormHandlerContainers.holdsHandlerList(container) ? container
            : FormModelAccess.singleReference(container, FEATURE_EXT_INFO);
        EStructuralFeature handlersFeat = listOwner.eClass().getEStructuralFeature(KEY_HANDLERS);
        EClass ehType = ((EReference)handlersFeat).getEReferenceType();
        return ehType != null ? ehType.getEStructuralFeature(FEATURE_EVENT) : null;
    }

    /**
     * The event-name spellings of an event handler: the English {@code name} and the Russian
     * {@code nameRu} of the {@code event} it is bound to, blanks and duplicates dropped, English
     * first.
     *
     * <p>{@link #findFormHandler} matches EITHER spelling, so the token a caller searched with says
     * nothing about the one the model (and anything rendered from it) actually carries. A caller that
     * must name the matched event afterwards - e.g. to scope a marker query by the address EDT really
     * renders - has to ask the handler instead of reusing its own input. A handler slot with no
     * {@code event} reference (a form COMMAND's Action) yields an empty list.</p>
     *
     * <p>Reflective, so no compile-time form-model dependency. Call on the tx-bound form model.</p>
     *
     * @param handler the event handler, may be {@code null}
     * @return the event's spellings (never {@code null}; possibly empty)
     */
    public static List<String> eventNameSpellings(EObject handler)
    {
        if (handler == null)
        {
            return new ArrayList<>(2);
        }
        EStructuralFeature eventFeat = handler.eClass().getEStructuralFeature(FEATURE_EVENT);
        Object event = eventFeat instanceof EReference ? handler.eGet(eventFeat) : null;
        return event instanceof EObject ? eventSpellings((EObject)event) : new ArrayList<>(2);
    }

    /**
     * Whether an existing handler is bound to the SAME event as the one being written. Object
     * identity is not enough: a change of ext-info kind carries the handlers over to the new node
     * ({@code copyDataOfSameFeatures}), and they keep pointing at the PREVIOUS platform type's event
     * object while a fresh resolution answers with the new type's - two objects, one event, and a
     * duplicate the identity test would wave through.
     */
    static boolean boundToSameEvent(EObject handler, EObject event, List<String> spellings)
    {
        EStructuralFeature eventFeat = handler.eClass().getEStructuralFeature(FEATURE_EVENT);
        Object bound = eventFeat instanceof EReference ? handler.eGet(eventFeat) : null;
        if (bound == event)
        {
            return true;
        }
        if (!(bound instanceof EObject) || spellings.isEmpty())
        {
            return false;
        }
        for (String spelling : eventSpellings((EObject)bound))
        {
            if (spellings.contains(spelling))
            {
                return true;
            }
        }
        return false;
    }

    /** Both spellings an event answers to, English first; empty when it names itself neither way. */
    static List<String> eventSpellings(EObject event)
    {
        List<String> names = new ArrayList<>(2);
        if (event == null)
        {
            return names;
        }
        for (String feature : new String[] {FEATURE_NAME, FEATURE_NAME_RU})
        {
            String name = FormModelValues.stringFeature(event, feature);
            if (name != null && !name.isEmpty() && !names.contains(name))
            {
                names.add(name);
            }
        }
        return names;
    }

    /**
     * The event-leaf spellings the ADDRESS of a resolved handler can be written with - i.e. the
     * spellings a marker location for that handler may end in.
     *
     * <p>For the form root or a form ITEM this is the bound event's own
     * {@link #eventNameSpellings}. A form COMMAND, however, carries no platform event at all - its
     * single handler slot IS the {@code action} containment - so that list would be empty and a
     * caller scoping by it would be left with nothing but the spelling it happened to type. The
     * command's leaf is a FIXED token instead: {@link #findFormHandler} accepts the English
     * {@code Action} and its Russian equivalent alike, so BOTH are returned and an address written
     * in either language still scopes a project rendered in the other.</p>
     *
     * <p>The command is recognized by the resolved container's own EClass - the same criterion
     * {@link #findFormHandler} branches on, and the one a {@code Command} kind token is routed to by
     * {@link FormHandlerWriter#resolveHandlerContainer}.</p>
     *
     * <p>Reflective, so no compile-time form-model dependency. Call on the tx-bound form model.</p>
     *
     * @param container the resolved handler container (the form root, a form item or a form command),
     *     may be {@code null}
     * @param handler the matched handler slot, may be {@code null}
     * @return the spellings, English first, without duplicates (never {@code null})
     */
    public static List<String> handlerEventSpellings(EObject container, EObject handler)
    {
        if (container != null && ECLASS_FORM_COMMAND.equals(container.eClass().getName()))
        {
            return Arrays.asList(COMMAND_ACTION_EVENT, RU_ACTION);
        }
        return eventNameSpellings(handler);
    }

    /**
     * Re-points an EXISTING event handler on {@code container} (the form root, a form item or a form
     * COMMAND) to a different BSL procedure. For an item / the form root it finds the handler bound
     * to {@code eventName} (English or Russian, case-insensitive) and overwrites its procedure
     * {@code name}; for a form command ({@code ...Command.X.Handler.Action}) the single Action's
     * contained {@code CommandHandler} is renamed. Does NOT bind a new event (that is
     * {@code create_metadata} via {@link FormHandlerWriter#createHandler}); a missing handler is reported so the caller
     * can steer the user to create it - except a command action that EXISTS without a single handler
     * (an extension's interception list, or an action holding no handler at all), which create_metadata
     * would refuse, so its refusal names the removal first (issue #628). Reflective, so no
     * compile-time form-model dependency. Call on the tx-bound form model.
     *
     * @param container the form root, the owning form item or the form command (already resolved on
     *     the tx-bound model, see {@link FormHandlerWriter#resolveHandlerContainer})
     * @param eventName the event whose handler to rebind (e.g. {@code OnChange}, or {@code Action}
     *     for a command)
     * @param procName the new BSL handler procedure name (must be non-blank)
     * @return {@code null} on success, or a human-readable error message
     */
    public static String rebindHandler(EObject container, String eventName, String procName)
    {
        if (ECLASS_FORM_COMMAND.equals(container.eClass().getName()))
        {
            return rebindAction(container, eventName, procName);
        }
        if (!FormHandlerContainers.bindsHandlers(container))
        {
            FormHandlerContainers.raiseIfDeclaredHandlerContainer(container);
            return "The form element '" + container.eClass().getName() //$NON-NLS-1$
                + "' cannot hold event handlers."; //$NON-NLS-1$
        }
        if (procName == null || procName.isEmpty())
        {
            return "Provide the new handler procedure name in the 'procedure' property " //$NON-NLS-1$
                + "(e.g. {name:'procedure', value:'PriceOnChange'})."; //$NON-NLS-1$
        }
        EObject handler = findFormHandler(container, eventName);
        if (handler == null)
        {
            return "No event handler for '" + eventName + "' exists on this element to rebind. Use " //$NON-NLS-1$ //$NON-NLS-2$
                + "create_metadata on the handler FQN to bind it first."; //$NON-NLS-1$
        }
        FormModelValues.setStringFeature(handler, FEATURE_NAME, procName);
        return null;
    }

    private static String rebindAction(EObject container, String eventName, String procName)
    {
        // A command's single handler "event" is its Action: rename the CommandHandler inside the
        // action containment (the pair createCommandAction builds).
        if (procName == null || procName.isEmpty())
        {
            return "Provide the new handler procedure name in the 'procedure' property " //$NON-NLS-1$
                + "(e.g. {name:'procedure', value:'PriceOnChange'})."; //$NON-NLS-1$
        }
        if (!FormCommandAction.isActionToken(eventName))
        {
            return ERR_EVENT_PREFIX + eventName + "' is not valid for a form command" //$NON-NLS-1$
                + ". Available events: " + COMMAND_ACTION_EVENT; //$NON-NLS-1$
        }
        EObject action = FormModelAccess.singleReference(container, FEATURE_ACTION);
        EObject handler = action != null ? FormModelAccess.singleReference(action, FEATURE_HANDLER) : null;
        if (handler == null)
        {
            // Only a MISSING action is bound "first" by create_metadata; an existing one that
            // holds no single handler would be refused there as existing - a loop (issue #628).
            return action == null
                ? "No event handler for '" + eventName + "' exists on this element to rebind. " //$NON-NLS-1$ //$NON-NLS-2$
                    + "Use create_metadata on the handler FQN to bind it first." //$NON-NLS-1$
                : FormCommandAction.commandActionNotRebindable(container, action);
        }
        FormModelValues.setStringFeature(handler, FEATURE_NAME, procName);
        return null;
    }
}
