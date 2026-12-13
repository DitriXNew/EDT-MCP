/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Creates the single action of a form command and diagnoses incompatible bindings. */
public final class FormCommandAction
{
    private FormCommandAction()
    {
    }

    private static final String ECLASS_COMMAND_HANDLER = "CommandHandler"; //$NON-NLS-1$
    private static final String ECLASS_FORM_COMMAND_HANDLER_CONTAINER = "FormCommandHandlerContainer"; //$NON-NLS-1$

    /**
     * Binds the ACTION handler of a form command ({@code ...Command.X.Handler.Action}): a command has
     * no platform events, only the single {@code action} containment, so the "event" leaf must be
     * {@code Action} (or its Russian equivalent). Builds the same
     * {@code FormCommandHandlerContainer}/{@code CommandHandler} pair the platform's
     * {@code ModelUtils.setCommandHandler} builds; the BSL procedure name defaults to the COMMAND name
     * (the EDT UI's suggestion), not the event name. A command has ONE action: a second bind is
     * refused by {@link #commandActionExistsRefusal}, which names what is bound and how to change it.
     */
    static String createCommandAction(EObject command, String eventName, String procName,
        String[] createdKind, String handlerFqn)
    {
        if (!isActionToken(eventName))
        {
            return ERR_EVENT_PREFIX + eventName + "' is not valid for a form command" //$NON-NLS-1$
                + ". Available events: " + COMMAND_ACTION_EVENT; //$NON-NLS-1$
        }
        EStructuralFeature actionFeat = command.eClass().getEStructuralFeature(FEATURE_ACTION);
        if (!(actionFeat instanceof EReference))
        {
            throw FormModelAccess.modelLacks("This form model does not support a command action handler."); //$NON-NLS-1$
        }
        if (command.eGet(actionFeat) != null)
        {
            return commandActionExistsRefusal(command, handlerFqn);
        }
        bindAction(command, actionFeat, procName, createdKind);
        return null;
    }

    private static void bindAction(EObject command, EStructuralFeature actionFeat, String procName,
        String[] createdKind)
    {
        EObject container = FormModelAccess.createFromClassifier(command, ECLASS_FORM_COMMAND_HANDLER_CONTAINER);
        EObject handler = FormModelAccess.createFromClassifier(command, ECLASS_COMMAND_HANDLER);
        EStructuralFeature handlerFeat =
            container != null ? container.eClass().getEStructuralFeature(FEATURE_HANDLER) : null;
        if (handler == null || !(handlerFeat instanceof EReference))
        {
            throw FormModelAccess.modelLacks("Cannot create a command action handler for this form model."); //$NON-NLS-1$
        }
        String proc = (procName == null || procName.isEmpty())
            ? FormModelValues.stringFeature(command, FEATURE_NAME) : procName;
        FormModelValues.setStringFeature(handler, FEATURE_NAME, proc);
        container.eSet(handlerFeat, handler);
        command.eSet(actionFeat, container);
        FormModelValues.recordKind(handler, createdKind);
    }

    /**
     * The refusal for a second create of a form command's action (issue #628). The reporter met an
     * action it did not know was there and could see neither what it was bound to nor how to change
     * it, so the text names the command, what its action is bound to - read by
     * {@link FormStructureReader#actionHandlerOf}, the very text the Commands table's "Action handler"
     * column shows - and the route that changes it. The route follows the action's SHAPE, because
     * only one shape can be rebound:
     * <ul>
     * <li>a single {@code handler} ({@code FormCommandHandlerContainer}) is rebound by modify_metadata
     * on the same handler FQN with a {@code procedure} property ({@link FormEventBinding#rebindHandler} renames it),
     * or removed by delete_metadata;</li>
     * <li>a {@code handlers} list ({@code FormExtensionCommandHandlerContainer} - an extension's
     * interception) cannot be rebound, which {@link FormEventBinding#rebindHandler} says too, so only the removal of
     * the whole action is named;</li>
     * <li>an action holding neither - a {@code FormCommandHandlerContainer} whose optional
     * {@code handler} is unset - has no procedure to rebind. delete_metadata removes an action of ANY
     * shape on this address ({@link FormEventBinding#findFormHandler} hands it the action itself), after which the
     * same create binds a fresh one, so that pair is the route named.</li>
     * </ul>
     * Package-visible for the headless unit test.
     *
     * @param command the form command whose action already exists
     * @param handlerFqn the handler FQN the caller sent, or {@code null} - the route then points at
     *     "this same handler FQN"
     * @return the refusal text
     */
    static String commandActionExistsRefusal(EObject command, String handlerFqn)
    {
        String commandName = FormModelValues.stringFeature(command, FEATURE_NAME);
        String exists = "The action of form command '" + (commandName == null ? "" : commandName) //$NON-NLS-1$ //$NON-NLS-2$
            + "' already exists"; //$NON-NLS-1$
        EObject action = FormModelAccess.singleReference(command, FEATURE_ACTION);
        if (action == null)
        {
            return exists + "."; //$NON-NLS-1$
        }
        String bound = FormStructureReader.actionHandlerOf(command);
        if (FormModelAccess.singleReference(action, FEATURE_HANDLER) != null)
        {
            return exists + ": it is bound to " + FormHandlerRefusals.boundProcedurePhrase(bound) //$NON-NLS-1$
                + ". create_metadata binds only an action the command does not have yet - to bind the " //$NON-NLS-1$
                + "command to another procedure, call modify_metadata on " + FormHandlerRefusals.handlerRouteAddress(handlerFqn) //$NON-NLS-1$
                + " with a 'procedure' property; to remove the binding, call delete_metadata on it."; //$NON-NLS-1$
        }
        if (FormHandlerContainers.holdsHandlerList(action))
        {
            return exists + ": it holds " + (bound.isEmpty() //$NON-NLS-1$
                ? "an empty extension interception handler list" //$NON-NLS-1$
                : "the extension interception handlers '" + bound + "'") //$NON-NLS-1$ //$NON-NLS-2$
                + ". modify_metadata cannot rebind interception handlers; to remove the whole action, " //$NON-NLS-1$
                + "call delete_metadata on " + FormHandlerRefusals.handlerRouteAddress(handlerFqn) + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return exists + " but holds no single handler, so there is no procedure to rebind on it: " //$NON-NLS-1$
            + "remove it with delete_metadata on " + FormHandlerRefusals.handlerRouteAddress(handlerFqn) //$NON-NLS-1$
            + ", then repeat this create_metadata call."; //$NON-NLS-1$
    }

    /**
     * Why an EXISTING command action that carries no single handler cannot be rebound (issue #628).
     * Its create is refused while the action exists, so the "bind it first with create_metadata"
     * advice a missing action gets would loop here. delete_metadata on the same handler FQN removes
     * an action of ANY shape ({@link FormEventBinding#findFormHandler} hands it the action itself), so that is the
     * route named: for an extension's interception list the removal of the whole action; for an
     * action that holds no handler at all the removal followed by a fresh create_metadata bind.
     *
     * @param command the form command
     * @param action its existing action, which holds no single {@code handler}
     * @return the refusal text
     */
    static String commandActionNotRebindable(EObject command, EObject action)
    {
        if (FormHandlerContainers.holdsHandlerList(action))
        {
            String bound = FormStructureReader.actionHandlerOf(command);
            return "This command's action holds extension interception handlers" //$NON-NLS-1$
                + (bound.isEmpty() ? "" : " ('" + bound + "')") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "; modify_metadata cannot rebind them - remove the action with delete_metadata on " //$NON-NLS-1$
                + "this FQN."; //$NON-NLS-1$
        }
        return "This command's action exists but holds no single handler, so modify_metadata has no " //$NON-NLS-1$
            + "procedure to rebind on it - remove the action with delete_metadata on this FQN, then " //$NON-NLS-1$
            + "bind it with create_metadata on this FQN."; //$NON-NLS-1$
    }

    /**
     * Whether the handler FQN leaf addresses a command's Action (English or Russian). Public because
     * modify_metadata refuses the same spellings as PROPERTY names on a form command and routes them
     * to this handler member instead (issue #628): one definition of the action's spellings.
     *
     * @param eventName the leaf (or property name) to test, may be {@code null}
     * @return {@code true} for {@code Action} (any case) or its Russian spelling
     */
    public static boolean isActionToken(String eventName)
    {
        return COMMAND_ACTION_EVENT.equalsIgnoreCase(eventName)
            || (eventName != null && RU_ACTION.equalsIgnoreCase(eventName.trim()));
    }
}
