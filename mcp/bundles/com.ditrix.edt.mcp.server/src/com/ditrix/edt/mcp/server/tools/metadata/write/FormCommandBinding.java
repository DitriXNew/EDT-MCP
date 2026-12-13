/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.KEY_VALUE;
import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PROP_HANDLER;
import static com.ditrix.edt.mcp.server.utils.MetadataPropertyValues.asString;

import java.util.List;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.FormCommandAction;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.google.gson.JsonObject;

public final class FormCommandBinding
{
    private FormCommandBinding() { }

    /**
     * Validates a handler-rebind request on a handler / item-level FQN. A handler FQN supports only
     * REBINDING its BSL procedure, and that rebind is structural so it must not be mixed with other
     * property changes. Returns a JSON error to refuse the call - when no {@code procedure} value was
     * supplied ({@code procName == null}), or when the rebind is mixed with another property change -
     * or {@code null} when the rebind is valid and the caller may proceed to {@link FormStructuralEdit#rebindFormHandler}.
     * Pure (no model mutation): reads only the supplied property list.
     */
    static String validateHandlerRebind(List<JsonObject> properties, String procName)
    {
        if (procName != null)
        {
            // A handler rebind is structural and must not be mixed with other property changes in
            // one call - the same policy the move ('parent'/'position') and button-command
            // ('command') branches enforce. Reject BEFORE any mutation.
            String mixed = firstNonHandlerRebindProperty(properties);
            if (mixed != null)
            {
                return ToolResult.error("Rebinding a handler's procedure ('procedure') cannot be " //$NON-NLS-1$
                    + "combined with other property changes ('" + mixed + "') in one call. Rebind " //$NON-NLS-1$ //$NON-NLS-2$
                    + "the procedure first, then make the other changes in a separate call.").toJson(); //$NON-NLS-1$
            }
            return null;
        }
        return ToolResult.error("On a form event-handler FQN, modify_metadata can only REBIND the " //$NON-NLS-1$
            + "bound procedure - pass a 'procedure' property (e.g. {name:'procedure', " //$NON-NLS-1$
            + "value:'NewProc'}). To bind a new event use create_metadata, to remove it " //$NON-NLS-1$
            + "delete_metadata.").toJson(); //$NON-NLS-1$
    }

    /**
     * The new BSL procedure name from a {@code procedure} (or {@code handler} alias) property on a
     * handler-rebind call, or {@code null} when no such property is present. The same key
     * {@code create_metadata} accepts when binding a handler.
     */
    static String handlerProcedureValue(List<JsonObject> properties)
    {
        for (JsonObject prop : properties)
        {
            String name = asString(prop.get("name")); //$NON-NLS-1$
            if (FormStructuralEdit.PROP_PROCEDURE.equalsIgnoreCase(name) || PROP_HANDLER.equalsIgnoreCase(name))
            {
                return asString(prop.get(KEY_VALUE));
            }
        }
        return null;
    }

    /**
     * The name of the first property that is NOT the handler-rebind property ({@code procedure} /
     * {@code handler} alias), or {@code null} when the list carries only rebind properties. Used to
     * REJECT a handler-rebind call that mixes in other property changes (which the rebind path would
     * otherwise silently drop). Package-visible for tests.
     */
    public static String firstNonHandlerRebindProperty(List<JsonObject> properties)
    {
        for (JsonObject prop : properties)
        {
            String name = asString(prop.get("name")); //$NON-NLS-1$
            if (!FormStructuralEdit.PROP_PROCEDURE.equalsIgnoreCase(name) && !PROP_HANDLER.equalsIgnoreCase(name))
            {
                return name;
            }
        }
        return null;
    }

    /**
     * The first property name that asks to set a form COMMAND's action, or {@code null} when none
     * does (issue #628). A command's action is its handler member, not a property, so these names are
     * refused with that member's route on a command: the designer's {@code Action} - in any case, or
     * its Russian spelling: the leaf {@link FormCommandAction#isActionToken} accepts - and the
     * handler-rebind names {@code procedure} / {@code handler}. EXACT names only, so a real
     * FormCommand property that merely starts alike ({@code actionPurpose}) still reaches the
     * property pipeline. Package-visible for tests.
     *
     * @param properties the requested property changes
     * @return the first such name as the caller spelled it, or {@code null}
     */
    public static String firstCommandActionProperty(List<JsonObject> properties)
    {
        for (JsonObject prop : properties)
        {
            String name = asString(prop.get("name")); //$NON-NLS-1$
            if (FormStructuralEdit.PROP_PROCEDURE.equalsIgnoreCase(name) || PROP_HANDLER.equalsIgnoreCase(name)
                || FormCommandAction.isActionToken(name))
            {
                return name;
            }
        }
        return null;
    }

    /**
     * The action-like property (see {@link #firstCommandActionProperty}) a batch sends to a form
     * member of {@code kind}, or {@code null} (issue #628). Only a form COMMAND has an action: on any
     * other kind these names are ordinary unknown properties, refused by the property pipeline with
     * that member's own assignable list - never with a {@code ...Handler.Action} address the member
     * cannot have. Package-visible for tests.
     *
     * @param kind the member's kind ({@link com.ditrix.edt.mcp.server.utils.FormKindTokens#kindForToken}), may be {@code null}
     * @param properties the requested property changes
     * @return the first action-like name on a command, or {@code null}
     */
    public static String commandActionPropertyOf(FormElementWriter.Kind kind, List<JsonObject> properties)
    {
        return kind == FormElementWriter.Kind.COMMAND ? firstCommandActionProperty(properties) : null;
    }

    /**
     * The refusal for an action-like property on a form COMMAND (issue #628): instead of the bare
     * assignable list - whose {@code actionPurpose} the reporter read as "the action cannot be set
     * through MCP" - it names the handler member that IS the command's action and the routes to it:
     * create_metadata binds it, modify_metadata with a {@code procedure} property rebinds a
     * single-handler action, and an action without one - an extension's interception list, which
     * {@link com.ditrix.edt.mcp.server.utils.FormEventBinding#rebindHandler} cannot rename - is removed with delete_metadata, which
     * takes an action of any shape. The text is the same whatever the command's action is, so each
     * clause says which action it applies to. Package-visible for tests.
     *
     * @param commandFqn the FQN of the command the property was sent to
     * @param propertyName the property name as the caller spelled it
     * @return the ready JSON error
     */
    public static String commandActionPropertyRefusal(String commandFqn, String propertyName)
    {
        String handlerFqn = commandFqn + ".Handler.Action"; //$NON-NLS-1$
        return ToolResult.error("Property '" + propertyName + "' is not assignable on FormCommand: " //$NON-NLS-1$ //$NON-NLS-2$
            + "a form command's action (the designer's Action property, the BSL procedure the command " //$NON-NLS-1$
            + "runs) is its handler member '" + handlerFqn + "'. Bind it with create_metadata on that " //$NON-NLS-1$ //$NON-NLS-2$
            + "FQN (the optional 'procedure' property names the procedure and defaults to the command " //$NON-NLS-1$
            + "name); if the command already has an action, rebind it with modify_metadata on that FQN " //$NON-NLS-1$
            + "and a 'procedure' property. An action that holds no single handler (an extension's " //$NON-NLS-1$
            + "interception list) cannot be rebound - remove it with delete_metadata on that FQN.") //$NON-NLS-1$
            .toJson();
    }
}
