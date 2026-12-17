/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.KEY_VALUE;
import static com.ditrix.edt.mcp.server.utils.MetadataPropertyValues.asString;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.version.Version;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.FormAddressAdvice;
import com.ditrix.edt.mcp.server.utils.FormButtonCommand;
import com.ditrix.edt.mcp.server.utils.FormButtonWriter;
import com.ditrix.edt.mcp.server.utils.FormEventBinding;
import com.ditrix.edt.mcp.server.utils.FormHandlerWriter;
import com.ditrix.edt.mcp.server.utils.FormItemMove;
import com.ditrix.edt.mcp.server.utils.FormKindTokens;
import com.ditrix.edt.mcp.server.utils.FormMemberLookup;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.MetadataLanguageUtils;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.Refusals;

import com.google.gson.JsonObject;

/** Structural edits that require resolving the addressed form member inside the write transaction. */
record FormStructuralEdit(IProject project, MetadataScope scope, String normFqn, FormElementWriter.FormMemberRef ref,
    Function<Exception, String> causeMessage)
{
    private static final String KIND_2 = " (kind '"; //$NON-NLS-1$

    /** Error message prefix for an unresolved form FQN. */
    static final String ERR_FORM_NOT_FOUND_PREFIX = "Form not found for '"; //$NON-NLS-1$

    /**
     * The tail of a form "not found" message: the kind-mismatch advice when there is one (issue
     * #343), otherwise the branch's own generic pointer. Keeps every form miss in this tool phrased
     * the same way - name the kind that found nothing, then either explain what DOES bear the name or
     * point at {@code get_metadata_details}.
     *
     * @param advice the advice from {@code FormAddressAdvice} (never {@code null}, possibly empty)
     * @param fallback the generic tail to use when there is no advice
     * @return the tail to append
     */
    static String advisedOr(String advice, String fallback)
    {
        return advice.isEmpty() ? fallback : advice;
    }

    /**
     * The move property names (the structural re-parent / reorder of a form item): {@code parent}
     * (the destination container - a group, the {@code AutoCommandBar} token, a table - or the form
     * name / blank for the form root) and {@code position}
     * (the destination order: {@code first} / {@code last} / {@code before:<name>} / {@code after:<name>}
     * / a 0-based integer index). They are bilingual: ru {@code roditel} / ru {@code poziciya}.
     */
    private static final String PROP_PARENT = "parent"; //$NON-NLS-1$
    private static final String PROP_POSITION = "position"; //$NON-NLS-1$
    // ru "родитель" (roditel) / "позиция" (poziciya) - pure-ASCII source (matching the rest of the project).
    private static final String RU_PROP_PARENT =
        MetadataLanguageUtils.cp(0x0440, 0x043e, 0x0434, 0x0438, 0x0442, 0x0435, 0x043b, 0x044c);
    private static final String RU_PROP_POSITION =
        MetadataLanguageUtils.cp(0x043f, 0x043e, 0x0437, 0x0438, 0x0446, 0x0438, 0x044f);

    /** Whether a property name is the {@code parent} move property (English or Russian). */
    private static boolean isParentProp(String name)
    {
        return PROP_PARENT.equalsIgnoreCase(name) || RU_PROP_PARENT.equalsIgnoreCase(name);
    }

    /** Whether a property name is the {@code position} move property (English or Russian). */
    private static boolean isPositionProp(String name)
    {
        return PROP_POSITION.equalsIgnoreCase(name) || RU_PROP_POSITION.equalsIgnoreCase(name);
    }

    /** Whether any property in the list is a move property ({@code parent} / {@code position}). */
    static boolean hasMoveProperty(List<JsonObject> properties)
    {
        for (JsonObject prop : properties)
        {
            String name = asString(prop.get("name")); //$NON-NLS-1$
            if (isParentProp(name) || isPositionProp(name))
            {
                return true;
            }
        }
        return false;
    }

    static final String PROP_PROCEDURE = "procedure"; //$NON-NLS-1$
    private static final String PROP_COMMAND = "command"; //$NON-NLS-1$
    private static final String PROP_COMMAND_NAME = "commandName"; //$NON-NLS-1$

    /** Whether any property in the list re-points a button at a form command ({@code command}). */
    static boolean hasCommandProperty(List<JsonObject> properties)
    {
        for (JsonObject prop : properties)
        {
            String name = asString(prop.get("name")); //$NON-NLS-1$
            if (PROP_COMMAND.equalsIgnoreCase(name) || PROP_COMMAND_NAME.equalsIgnoreCase(name))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Moves / reorders a form ITEM addressed by {@code ref} (a field / group / decoration / button /
     * table), expressed as the {@code parent} and/or {@code position} move properties. Resolves the
     * MD-form, opens ONE BM write transaction on the re-fetched content form, re-parents / reorders the
     * item via {@link FormItemMove#moveItem} (which rejects an ambiguous / missing item, an
     * unknown parent - the error advertises the {@code AutoCommandBar} token - a placement the
     * designer forbids and a containment cycle, rolling the tx back), then
     * force-exports the CONTENT form to its {@code Form.form} on disk - the same persistence path the
     * property-modify branch uses. Position semantics match the dedicated move primitive exactly (the
     * integer index is the desired FINAL 0-based position).
     */
    String moveFormItem(List<JsonObject> properties)
    {
        // A move addresses a form ITEM only - never an attribute / command (which are not in the items
        // tree and have no position / parent).
        FormElementWriter.Kind kind = FormKindTokens.kindForToken(ref.kindToken);
        if (kind == FormElementWriter.Kind.ATTRIBUTE || kind == FormElementWriter.Kind.COMMAND
            || kind == FormElementWriter.Kind.COLUMN
            || kind == FormElementWriter.Kind.PARAMETER)
        {
            return ToolResult.error("'parent' / 'position' move a form ITEM (field / group / " //$NON-NLS-1$
                + "decoration / button / table); a form " + ref.kindToken + " is not positioned. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Address the item by its FQN, e.g. 'Type.Object.Form.FormName.Field.Price'.").toJson(); //$NON-NLS-1$
        }

        return move(properties);
    }

    private String move(List<JsonObject> properties)
    {
        // A move is structural - it must not be mixed with ordinary property changes in one call.
        String targetParent = null;
        boolean hasParent = false;
        String position = null;
        boolean hasPosition = false;
        for (JsonObject prop : properties)
        {
            String name = asString(prop.get("name")); //$NON-NLS-1$
            if (isParentProp(name))
            {
                targetParent = asString(prop.get(KEY_VALUE));
                hasParent = true;
            }
            else if (isPositionProp(name))
            {
                position = asString(prop.get(KEY_VALUE));
                hasPosition = true;
            }
            else
            {
                return ToolResult.error("A move ('parent' / 'position') cannot be combined with other " //$NON-NLS-1$
                    + "property changes ('" + name + "') in one call. Move the item first, then modify " //$NON-NLS-1$ //$NON-NLS-2$
                    + "its properties in a separate call.").toJson(); //$NON-NLS-1$
            }
        }
        if (!hasParent && !hasPosition)
        {
            return ToolResult.error("Nothing to move: provide 'parent' (to re-parent) and/or " //$NON-NLS-1$
                + "'position' (to reorder).").toJson(); //$NON-NLS-1$
        }
        // A null parent keeps the current one. An explicit empty parent means the root.
        String parent = hasParent ? Objects.toString(targetParent, "") : null; //$NON-NLS-1$
        List<String> applied = new ArrayList<>();
        if (hasParent) { applied.add(PROP_PARENT); }
        if (hasPosition) { applied.add(PROP_POSITION); }
        return writeMove(parent, position, applied);
    }

    private String writeMove(String parent, String position, List<String> applied)
    {
        final String itemName = ref.name;
        final String[] destination = new String[1];
        final boolean persisted;
        try
        {
            FormElementWriter.FormEditContext fctx = FormElementWriter.resolveForEdit(project,
                scope, ref.formPath,
                ERR_FORM_NOT_FOUND_PREFIX + normFqn + "'. Address a form item as " //$NON-NLS-1$
                    + "'Type.Object.Form.FormName.<Kind>.Name' or 'CommonForm.FormName.<Kind>.Name'."); //$NON-NLS-1$
            final String mdFormName = HostKind.current() == HostKind.HEADLESS
                ? fctx.read(MdObject::getName) : fctx.mdForm.getName();
            persisted = FormElementWriter.writeEditableForm(fctx, "MoveFormItem", //$NON-NLS-1$
                (formModel, tx) ->
                {
                    // The addressed move goes through the SAME kind-aware resolver the property /
                    // delete / read paths use (issue #343): 'Button.<a field>' with a 'parent'
                    // property must not move the field. The strict variant additionally rejects an
                    // ambiguous name instead of moving the first match.
                    EObject item = FormMemberLookup.resolveUniqueFormMember(formModel, ref);
                    if (item == null)
                    {
                        throw new FormValidationException(ToolResult.error("Form item not found: " //$NON-NLS-1$
                            + itemName + KIND_2 + ref.kindToken + "') on " + ref.formPath //$NON-NLS-1$
                            + advisedOr(FormAddressAdvice.kindMismatchAdvice(formModel, ref.kindToken,
                                itemName, normFqn),
                                ". Use get_metadata_details on the form to inspect its items.")) //$NON-NLS-1$
                            .toJson());
                    }
                    destination[0] = FormItemMove.moveResolvedItem(formModel, item, itemName,
                        parent, position, mdFormName);
                });
        }
        catch (Exception e)
        {
            return moveFormItemError(e);
        }

        return ToolResult.success()
            .put(McpKeys.ACTION, PropertyWriteOutcome.VAL_MODIFIED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put(PropertyWriteOutcome.KEY_APPLIED, applied)
            .put(PropertyWriteOutcome.KEY_PERSISTED, persisted)
            .put("destination", destination[0]) //$NON-NLS-1$
            .put(McpKeys.MESSAGE, "Moved form item '" + itemName + "' to " + destination[0]) //$NON-NLS-1$ //$NON-NLS-2$
            .toJson();
    }

    /**
     * Maps a failure from the {@link #moveFormItem} write transaction to its error JSON: a structured
     * {@link FormValidationException} payload when present (the move primitive rejected the item / parent /
     * placement and rolled the tx back), otherwise a generic "Failed to move form item" error built from
     * the unwrapped cause message. Mirrors the catch arm of {@code moveFormItem} verbatim.
     */
    private String moveFormItemError(Exception e)
    {
        String validationJson = FormValidationException.jsonOf(e);
        if (validationJson != null)
        {
            return validationJson;
        }
        Refusals.log("Error moving form item", e); //$NON-NLS-1$
        return ToolResult.error("Failed to move form item: " + causeMessage.apply(e)).toJson(); //$NON-NLS-1$
    }

    /**
     * REBINDS an existing event handler (addressed by a handler FQN, {@code ...Handler.Event} at form
     * or item level) to a different BSL procedure {@code procName}. Resolves the MD-form, opens ONE BM
     * write transaction on the re-fetched content form, resolves the handler's CONTAINER via
     * {@link FormHandlerWriter#resolveHandlerContainer} (the form root, the named item, or the form
     * COMMAND for a {@code ...Command.C.Handler.Action} FQN - so a command's Action procedure is
     * rebindable too), re-points the existing handler via {@link
     * FormEventBinding#rebindHandler} (which fails clearly when no handler for the event exists, so the
     * tx rolls back), then force-exports the CONTENT form to its {@code Form.form} on disk - the same
     * persistence path the property-modify branch uses. Does NOT bind a NEW event (that is
     * create_metadata's job); a single {@code procedure} property is the whole change.
     */
    String rebindFormHandler(String procName)
    {
        final String eventName = ref.name;
        final boolean commandOwner = ref.isItemLevel()
            && FormKindTokens.kindForToken(ref.itemKindToken) == FormElementWriter.Kind.COMMAND;
        // The advice may quote a corrected handler address, and whether the corrected owner really
        // carries that event is a question only the platform type can answer - hence the version.
        final Version version = com.ditrix.edt.mcp.server.utils.ProjectContext.platformVersion(project);
        final boolean persisted;
        try
        {
            FormElementWriter.FormEditContext fctx = FormElementWriter.resolveForEdit(project,
                scope, ref.formPath,
                ERR_FORM_NOT_FOUND_PREFIX + normFqn + "'. Address a handler as " //$NON-NLS-1$
                    + "'Type.Object.Form.FormName.Handler.Event' or " //$NON-NLS-1$
                    + "'Type.Object.Form.FormName.<ItemKind>.<ItemName>.Handler.Event'."); //$NON-NLS-1$
            persisted = FormElementWriter.writeEditableForm(fctx, "RebindFormHandler", //$NON-NLS-1$
                (formModel, tx) ->
                {
                    // Form-level handlers live on the form root; item-level handlers on the named
                    // item; a COMMAND ref (...Command.C.Handler.Action) on the form command - the
                    // same resolution create_metadata / delete_metadata use.
                    EObject container = FormHandlerWriter.resolveHandlerContainer(formModel, ref);
                    if (container == null)
                    {
                        // The OWNER's kind is resolved too (issue #343): an item of that name under
                        // another kind is named, with the corrected address. The message then names
                        // the KIND that found nothing, so it cannot read as a lie about the element.
                        String advice =
                            FormAddressAdvice.handlerOwnerKindMismatchAdvice(formModel, ref,
                                normFqn, version);
                        throw new FormValidationException(ToolResult.error((commandOwner
                            ? "Form command not found: " : "Form item not found: ") + ref.itemName //$NON-NLS-1$ //$NON-NLS-2$
                            + (advice.isEmpty()
                                ? ". Use get_metadata_details to inspect the form items." //$NON-NLS-1$
                                : KIND_2 + ref.itemKindToken + "')" + advice)).toJson()); //$NON-NLS-1$
                    }
                    String err = FormEventBinding.rebindHandler(container, eventName, procName);
                    if (err != null)
                    {
                        throw new FormValidationException(ToolResult.error(err).toJson());
                    }
                });
        }
        catch (Exception e)
        {
            String validationJson = FormValidationException.jsonOf(e);
            if (validationJson != null)
            {
                return validationJson;
            }
            Log.error("Error rebinding form handler", e); //$NON-NLS-1$
            return ToolResult.error("Failed to rebind form handler: " + causeMessage.apply(e)).toJson(); //$NON-NLS-1$
        }

        return ToolResult.success()
            .put(McpKeys.ACTION, PropertyWriteOutcome.VAL_MODIFIED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put(PropertyWriteOutcome.KEY_APPLIED, java.util.Collections.singletonList(PROP_PROCEDURE))
            .put(PropertyWriteOutcome.KEY_PERSISTED, persisted)
            .put(McpKeys.MESSAGE, "Rebound the handler for event '" + eventName + "' to procedure '" //$NON-NLS-1$ //$NON-NLS-2$
                + procName + "'") //$NON-NLS-1$
            .toJson();
    }

    /**
     * RE-POINTS an existing button (a Button form item) at a different (existing) form command. A
     * button's {@code commandName} references a FormCommand (a form-model object, not an mdclass
     * object), so it is not introspector-assignable and is rebound here. Resolves the MD-form, opens ONE
     * BM write transaction on the re-fetched content form, resolves the button and re-points it via
     * {@link FormButtonWriter#rebindButtonCommand} (which validates the command exists, rolling the tx
     * back otherwise), then force-exports the CONTENT form to its {@code Form.form} on disk. A
     * {@code command} change is structural-by-reference and must not be mixed with other property
     * changes in one call.
     */
    String rebindButtonCommand(List<JsonObject> properties)
    {
        String commandName = null;
        for (JsonObject prop : properties)
        {
            String name = asString(prop.get("name")); //$NON-NLS-1$
            if (PROP_COMMAND.equalsIgnoreCase(name) || PROP_COMMAND_NAME.equalsIgnoreCase(name))
            {
                commandName = asString(prop.get(KEY_VALUE));
            }
            else
            {
                return ToolResult.error("Re-pointing a button's command ('command') cannot be combined " //$NON-NLS-1$
                    + "with other property changes ('" + name + "') in one call. Rebind the command " //$NON-NLS-1$ //$NON-NLS-2$
                    + "first, then modify the button's properties in a separate call.").toJson(); //$NON-NLS-1$
            }
        }
        if (commandName == null || commandName.isEmpty())
        {
            return ToolResult.error("Provide the form command to point the button at in the 'command' " //$NON-NLS-1$
                + "property (e.g. {name:'command', value:'Refresh'}).").toJson(); //$NON-NLS-1$
        }

        return writeButtonCommand(commandName);
    }

    private String writeButtonCommand(String commandName)
    {
        final String buttonName = ref.name;
        final boolean persisted;
        final String[] stored = new String[1];
        try
        {
            FormElementWriter.FormEditContext fctx = FormElementWriter.resolveForEdit(project,
                scope, ref.formPath,
                ERR_FORM_NOT_FOUND_PREFIX + normFqn + "'. Address a button as " //$NON-NLS-1$
                    + "'Type.Object.Form.FormName.Button.Name' or 'CommonForm.FormName.Button.Name'."); //$NON-NLS-1$
            persisted = FormElementWriter.writeEditableForm(fctx, "RebindButtonCommand", //$NON-NLS-1$
                (formModel, tx) ->
                {
                    // Strict resolution: the KIND is verified by the shared resolver (issue #343), so
                    // 'Button.<a field>' with a 'command' property cannot reach the field, and an
                    // AMBIGUOUS button name (several items by that name anywhere in the form-item
                    // tree) is rejected instead of silently re-pointing the first match (the strict
                    // lookup throws; the tx rolls back).
                    EObject button = FormMemberLookup.resolveUniqueFormMember(formModel, ref);
                    if (button == null)
                    {
                        throw new FormValidationException(ToolResult.error("Form button not found: " //$NON-NLS-1$
                            + buttonName + KIND_2 + ref.kindToken + "') on " + ref.formPath //$NON-NLS-1$
                            + advisedOr(FormAddressAdvice.kindMismatchAdvice(formModel, ref.kindToken,
                                buttonName, normFqn),
                                ". Use get_metadata_details to inspect the form items.")).toJson()); //$NON-NLS-1$
                    }
                    String err =
                        FormButtonWriter.rebindButtonCommand(formModel, button, commandName);
                    if (err != null)
                    {
                        throw new FormValidationException(ToolResult.error(err).toJson());
                    }
                    stored[0] = FormButtonCommand.storedCustomCommandRef(formModel, button);
                });
        }
        catch (Exception e)
        {
            String validationJson = FormValidationException.jsonOf(e);
            if (validationJson != null)
            {
                return validationJson;
            }
            Log.error("Error rebinding button command", e); //$NON-NLS-1$
            return ToolResult.error("Failed to rebind button command: " + causeMessage.apply(e)).toJson(); //$NON-NLS-1$
        }

        return ToolResult.success()
            .put(McpKeys.ACTION, PropertyWriteOutcome.VAL_MODIFIED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put(PropertyWriteOutcome.KEY_APPLIED, java.util.Collections.singletonList(PROP_COMMAND))
            .put(PropertyWriteOutcome.KEY_PERSISTED, persisted)
            .put(McpKeys.MESSAGE, "Re-pointed button '" + buttonName + "' at command '" //$NON-NLS-1$ //$NON-NLS-2$
                + (stored[0] != null ? stored[0] : commandName) + "'") //$NON-NLS-1$
            .toJson();
    }
}
