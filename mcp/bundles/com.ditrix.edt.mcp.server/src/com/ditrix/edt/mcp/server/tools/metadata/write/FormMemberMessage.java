/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.KEY_PERSISTED;
import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.VAL_CREATED;
import static com.ditrix.edt.mcp.server.tools.metadata.write.FormModuleInspection.FormModuleLook;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;

/** Builds a creation result and reports existing module methods with the same name. */
public final class FormMemberMessage
{
    private FormMemberMessage() {}

    /** The common part of a created form member's response; {@code tablePath} only for an additional column. */
    public static ToolResult formMemberResult(String normFqn, String kind, String name, boolean persisted,
        String tablePath)
    {
        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, VAL_CREATED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put("kind", kind) //$NON-NLS-1$
            .put("name", name) //$NON-NLS-1$
            .put(KEY_PERSISTED, persisted);
        if (tablePath != null)
        {
            result.put("tablePath", tablePath); //$NON-NLS-1$
        }
        return result;
    }

    // ---- a created form command's unbound action (issue #628) ------------------------------------

    /**
     * The success message of a created form member. A COMMAND's message says the command has no
     * action yet, after a look into the module of the form it was created on; every other kind keeps
     * {@code Created <fqn>} and reads no file.
     *
     * <p>Creating a command never binds its action - only {@code ...Command.C.Handler.Action} does - so
     * a created command is a button that does nothing until that second call. Told just "Created", an
     * agent wired dead buttons, even on a form whose module already held the procedure it meant. The
     * module is read best-effort and outside any BM transaction (it is a workspace file): a read that
     * fails costs the message its precision, never the create its success.</p>
     *
     * @param project the project the form was edited in; ITS module is read - for an adopted form, the
     *     extension's own copy, never the base configuration's
     * @param kind the created member's kind
     * @param fqn the address the member was created on, echoed back
     * @param ref the parsed address: the form path and the member name
     * @param mdForm the edited form as the model resolved it, or {@code null}
     * @return the message for the success payload
     */
    public static String formMemberSuccessMessage(IProject project, FormElementWriter.Kind kind, String fqn,
        FormElementWriter.FormMemberRef ref, MdObject mdForm)
    {
        FormModuleLook look = kind == FormElementWriter.Kind.COMMAND
            ? FormModuleInspection.lookIntoFormModule(project, ref.formPath, mdForm, ref.name) : FormModuleLook.NOTHING;
        return formMemberCreatedMessage(kind, fqn, ref.name, look);
    }

    /**
     * The text of {@link #formMemberSuccessMessage}. For a COMMAND it says the action is missing and
     * quotes the address that binds it, exactly as the caller can pass it back, together with what the
     * form module holds under the command's name.
     *
     * <p>Every route BINDS before a procedure is written, because the other order costs warnings: a
     * bind to a procedure that already exists changes only the form, EDT does not re-check the form
     * module then, and the procedure keeps its {@code module-unused-method} and
     * {@code module-structure-form-event-regions} warnings until the form's owner is revalidated
     * (issue #628, item 3). So, for what the module holds under the name:</p>
     * <ul>
     * <li>nothing (or there is no module, or it could not be read): bind the action, then write the
     * procedure the binding names - the command's own name by default. When a line of the module is a
     * shape the text scan cannot read, a procedure of that name may be hiding there, and the append
     * that would add one checks no names, so the advice to write it says so;</li>
     * <li>a PROCEDURE: binding it is the one call left - named the way the module writes it - and, as
     * the procedure came first, the revalidation that brings the module's warnings up to date;</li>
     * <li>a FUNCTION: the generic advice would give the module a second method of that name, so the
     * action is bound to a new name, and a procedure of that name is written afterwards.</li>
     * </ul>
     * Every variant ends a closed sentence: the written object's marker report is appended after it.
     *
     * @param kind the created member's kind
     * @param fqn the address the member was created on
     * @param name the member's name
     * @param look what the look into the form found: the module's method of that name, a line the
     *     scan cannot read, the owner to revalidate; {@link FormModuleLook#NOTHING} when there was
     *     nothing to look at
     * @return the message
     */
    public static String formMemberCreatedMessage(FormElementWriter.Kind kind, String fqn, String name,
        FormModuleLook look)
    {
        String created = "Created " + MetadataTypeUtils.toCanonicalEnglishFqn(fqn); //$NON-NLS-1$
        if (kind != FormElementWriter.Kind.COMMAND)
        {
            return created;
        }
        String action = "'" + MetadataTypeUtils.toCanonicalEnglishFqn(fqn) + ".Handler.Action'"; //$NON-NLS-1$ //$NON-NLS-2$
        String unbound = created + ". The command has no action yet, so a button bound to it does nothing"; //$NON-NLS-1$
        BslModuleUtils.TextMethod sameNamed = look != null ? look.sameNamed : null;
        if (sameNamed == null || !sameNamed.found)
        {
            String route = unbound + ": bind the action with create_metadata on " + action //$NON-NLS-1$
                + " (its 'procedure' defaults to the command name '" + name //$NON-NLS-1$
                + "'), then add that procedure with write_module_source"; //$NON-NLS-1$
            String unscanned = look != null ? look.unscanned : null;
            return unscanned == null ? route + "." //$NON-NLS-1$
                : route + " unless the form module already declares it: the module has " + unscanned //$NON-NLS-1$
                    + ", which this look-up cannot read."; //$NON-NLS-1$
        }
        String method = "'" + sameNamed.matchedName + "'"; //$NON-NLS-1$ //$NON-NLS-2$
        if (sameNamed.isFunction)
        {
            return unbound + ". The form module's " + method //$NON-NLS-1$
                + " is a function, and a command's action is a procedure, which cannot share that name: " //$NON-NLS-1$
                + "bind the action with create_metadata on " + action //$NON-NLS-1$
                + " with a new name as 'procedure', then add a procedure of that new name with " //$NON-NLS-1$
                + "write_module_source."; //$NON-NLS-1$
        }
        String owner = look.owner;
        String revalidated = owner != null ? "'" + owner + "'" : "the object that owns the form"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return unbound + ". The form module already has procedure " + method + ": create_metadata on " //$NON-NLS-1$ //$NON-NLS-2$
            + action + " with procedure " + method + " binds it in one call. Then run revalidate_objects on " //$NON-NLS-1$ //$NON-NLS-2$
            + revalidated + ": EDT does not re-check the form module on that bind, so until then its " //$NON-NLS-1$
            + "module-unused-method and module-structure-form-event-regions warnings on " + method //$NON-NLS-1$
            + " still treat it as unbound."; //$NON-NLS-1$
    }
}
