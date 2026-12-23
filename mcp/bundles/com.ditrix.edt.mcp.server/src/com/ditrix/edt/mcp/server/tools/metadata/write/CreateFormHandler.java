/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.*;

import java.util.List;
import java.util.Locale;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.Session;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.FormAddressAdvice;
import com.ditrix.edt.mcp.server.utils.FormHandlerWriter;
import com.ditrix.edt.mcp.server.utils.FormKindTokens;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.google.gson.JsonObject;

/** Validates the event or extension interception and writes the handler binding. */
final class CreateFormHandler
{
    private final Session session;

    CreateFormHandler(Session session)
    {
        this.session = session;
    }

    /**
     * Binds an event handler to a form root or to a form ITEM (the leaf is the EVENT name; the BSL
     * procedure name comes from a {@code procedure} property, defaulting to the event name). For an
     * item-level FQN ({@code ...Form.F.Field.Item.Handler.Event}) the handler attaches to the named
     * item; a COMMAND-level FQN ({@code ...Command.C.Handler.Action}) binds the command's single
     * Action (its procedure defaults to the COMMAND name). An unknown event is rejected with the
     * list of AVAILABLE events (the union of the element's base type and its extInfo sub-type)
     * localized to the configuration language.
     */
    String createFormHandler(String projectName, String normFqn,
        FormElementWriter.FormMemberRef ref, List<JsonObject> properties, String callType)
    {
        String[] procNameHolder = new String[1];
        String propError = parseHandlerProperties(properties, procNameHolder);
        if (propError != null)
        {
            return propError;
        }
        String procName = procNameHolder[0];

        ResolvedProject ctx = session.resolve(projectName, normFqn);
        if (ctx.hasError())
        {
            return ctx.error;
        }
        IProject project = ctx.project;

        final boolean extensionHandler = callType != null && !callType.trim().isEmpty();
        if (extensionHandler && !ExtensionOriginUtils.isExtensionProject(project))
        {
            return ToolResult.error("callType (extension event interception) is only valid in a " //$NON-NLS-1$
                + "configuration EXTENSION project. '" + projectName + "' is a base configuration: " //$NON-NLS-1$ //$NON-NLS-2$
                + "create a plain handler without callType, or target the extension project (and adopt " //$NON-NLS-1$
                + "the form there first via adopt_metadata_object).").toJson(); //$NON-NLS-1$
        }

        IV8ProjectManager v8ProjectManager = EdtAccess.projects().getV8ProjectManager();
        IV8Project v8Project = v8ProjectManager != null ? v8ProjectManager.getProject(project) : null;
        final Version version = v8Project != null ? v8Project.getVersion() : null;
        if (version == null)
        {
            return ToolResult.error("Cannot resolve the platform version needed to validate the form " //$NON-NLS-1$
                + "event.").toJson(); //$NON-NLS-1$
        }
        final String langCode = Session.read(ctx.project, () -> ctx.freshScope().defaultLanguageCode());

        final String eventName = ref.name;
        final String[] createdKind = new String[1];
        final boolean commandOwner =
            FormKindTokens.kindForToken(ref.itemKindToken) == FormElementWriter.Kind.COMMAND;
        final HandlerWriteSpec spec = new HandlerWriteSpec(ref, eventName, procName, version,
            langCode, callType, commandOwner, createdKind);
        final String formNotFound = handlerFormNotFound(normFqn, extensionHandler);

        final boolean persisted;
        try
        {
            FormElementWriter.FormEditContext fctx = FormElementWriter.resolveForEdit(project, ctx.scope,
                ref.formPath, formNotFound);
            persisted = FormElementWriter.writeEditableForm(fctx, "CreateFormHandler", //$NON-NLS-1$
                (formModel, tx) -> writeHandler(formModel, spec, normFqn));
        }
        catch (Exception e)
        {
            return formHandlerFailure(e);
        }

        return buildHandlerResult(new HandlerResultInfo(ref, normFqn, eventName, procName, callType,
            extensionHandler, createdKind[0], persisted));
    }

    private static String formHandlerFailure(Exception e)
    {
        String ready = FormValidationException.jsonOf(e);
        if (ready != null)
        {
            return ready;
        }
        Refusals.log("Error creating form handler", e); //$NON-NLS-1$
        return ToolResult.error("Failed to create form handler: " + Session.failure(e)).toJson(); //$NON-NLS-1$
    }

    /**
     * Immutable inputs for writing a form event handler inside the write transaction, grouping the
     * arguments so {@link #writeHandler} stays within the parameter limit.
     */
    private static final class HandlerWriteSpec
    {
        final FormElementWriter.FormMemberRef ref;
        final String eventName;
        final String procName;
        final Version version;
        final String langCode;
        final String callType;
        final boolean commandOwner;
        final String[] createdKind;

        HandlerWriteSpec(FormElementWriter.FormMemberRef ref, String eventName, String procName, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
            Version version, String langCode, String callType, boolean commandOwner,
            String[] createdKind)
        {
            this.ref = ref;
            this.eventName = eventName;
            this.procName = procName;
            this.version = version;
            this.langCode = langCode;
            this.callType = callType;
            this.commandOwner = commandOwner;
            this.createdKind = createdKind;
        }
    }

    /**
     * Builds the "form not found" advisory for a handler create. For an EXTENSION event handler the
     * most likely cause is that the base form was never adopted, so the message points at
     * adopt_metadata_object. Side-effect-free.
     */
    private static String handlerFormNotFound(String normFqn, boolean extensionHandler)
    {
        String formNotFound = "Form not found for '" + normFqn + "'. Address a form as " //$NON-NLS-1$ //$NON-NLS-2$
            + "'Type.Object.Form.FormName' or 'CommonForm.FormName'."; //$NON-NLS-1$
        if (extensionHandler)
        {
            formNotFound += " If this is a base form, adopt it into the extension first via " //$NON-NLS-1$
                + "adopt_metadata_object."; //$NON-NLS-1$
        }
        return formNotFound;
    }

    /**
     * Resolves the handler's container (form root, the named item, or the form command) on the
     * re-fetched content form and writes the handler. Form-level handlers attach to the form root;
     * item-level handlers ({@code ...Form.F.Field.Item.Handler.Event}) to the named item; a COMMAND
     * ref ({@code ...Form.F.Command.C.Handler.Action}) to the form command. Performs the BM mutation
     * inside the write transaction.
     *
     * <p>The OWNER's kind is part of that resolution (issue #343), so an address naming the wrong kind
     * ({@code ...Button.Price.Handler.OnChange} for a FIELD) no longer binds the handler to the
     * element that merely bears the name; the error then names the kind it actually has.</p>
     *
     * <p>{@code normFqn} also reaches the writer: a refused duplicate (an action or event that is
     * already bound) names the procedure it is bound to and the route that changes it on this very
     * address (issue #628).</p>
     *
     * @throws IllegalStateException if the container is missing or the writer rejects the event
     */
    private static void writeHandler(EObject formModel, HandlerWriteSpec spec, String normFqn)
    {
        EObject container = FormHandlerWriter.resolveHandlerContainer(formModel, spec.ref);
        if (container == null)
        {
            String advice =
                FormAddressAdvice.handlerOwnerKindMismatchAdvice(formModel, spec.ref, normFqn,
                    spec.version);
            // With advice the subject is the KIND, so the message names it: nothing of that kind
            // bears the name, even though something else does. Without it, the plain miss stands.
            String kindTail = " (kind '" + spec.ref.itemKindToken + "')"; //$NON-NLS-1$ //$NON-NLS-2$
            // Both raises are refusals built from OUR validation, so they are marked.
            if (spec.commandOwner)
            {
                throw Refusals.state("Form command not found: " + spec.ref.itemName //$NON-NLS-1$
                    + (advice.isEmpty() ? ". Create the command first, then add the handler." //$NON-NLS-1$
                        : kindTail + advice));
            }
            throw Refusals.state("Form item not found: " + spec.ref.itemName //$NON-NLS-1$
                + (advice.isEmpty() ? ". Create the item first, then add the handler." //$NON-NLS-1$
                    : kindTail + advice));
        }
        // The address the caller sent rides along: a refused DUPLICATE names it as the route that
        // changes the existing binding (issue #628).
        String err = FormHandlerWriter.createHandler(container,
            new FormHandlerWriter.HandlerSpec(spec.eventName, spec.procName, spec.callType), spec.version,
            spec.langCode, spec.createdKind, normFqn);
        if (err != null)
        {
            // A refusal: createHandler RAISES a model/platform failure (modelLacks) and only
            // RETURNS a caller refusal, so a returned string is always the caller being told no.
            throw Refusals.state(err);
        }
    }

    /**
     * Parses the handler {@code properties} array, resolving the optional BSL procedure name from a
     * {@code procedure} / {@code handler} property into {@code procNameHolder[0]}. Side-effect-free:
     * returns a JSON error string when a property is malformed or unsupported, or {@code null} on
     * success (the same error JSON the caller would otherwise have returned inline).
     */
    private String parseHandlerProperties(List<JsonObject> properties, String[] procNameHolder)
    {
        for (JsonObject prop : properties)
        {
            String pName = CreateMetadataService.asString(prop.get("name")); //$NON-NLS-1$
            if (pName == null || pName.isEmpty())
            {
                return ToolResult.error(ERR_PROPERTY_NEEDS_NAME).toJson();
            }
            switch (pName.toLowerCase(Locale.ROOT))
            {
                case "procedure": //$NON-NLS-1$
                case "handler": //$NON-NLS-1$
                    procNameHolder[0] = CreateMetadataService.asString(prop.get(KEY_VALUE));
                    break;
                default:
                    return ToolResult.error(ERR_PROPERTY_PREFIX + pName + "' is not supported for a form " //$NON-NLS-1$
                        + "handler. Use 'procedure' (the BSL handler procedure name; defaults to the " //$NON-NLS-1$
                        + "event name).").toJson(); //$NON-NLS-1$
            }
        }
        return null;
    }

    /**
     * Immutable description of a created form event handler, grouping the result inputs so
     * {@link #buildHandlerResult(HandlerResultInfo)} takes one holder instead of a long argument
     * list.
     */
    private static final class HandlerResultInfo
    {
        final FormElementWriter.FormMemberRef ref;
        final String normFqn;
        final String eventName;
        final String fProc;
        final String callType;
        final boolean extensionHandler;
        /** The kind reported by the writer ({@code null} =&gt; {@code "EventHandler"}). */
        final String createdKind;
        final boolean persisted;

        HandlerResultInfo(FormElementWriter.FormMemberRef ref, String normFqn, String eventName, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
            String fProc, String callType, boolean extensionHandler, String createdKind,
            boolean persisted)
        {
            this.ref = ref;
            this.normFqn = normFqn;
            this.eventName = eventName;
            this.fProc = fProc;
            this.callType = callType;
            this.extensionHandler = extensionHandler;
            this.createdKind = createdKind;
            this.persisted = persisted;
        }
    }

    /**
     * Builds the success JSON for a created form event handler (location string, message and result
     * fields). Side-effect-free: pure formatting of the already-applied change.
     */
    private String buildHandlerResult(HandlerResultInfo info)
    {
        String location = info.ref.isItemLevel()
            ? MetadataTypeUtils.toCanonicalEnglishFqn(info.ref.formPath) + "." + info.ref.itemName
            : MetadataTypeUtils.toCanonicalEnglishFqn(info.ref.formPath); //$NON-NLS-1$
        String effectiveProc =
            (info.fProc == null || info.fProc.isEmpty()) ? info.eventName : info.fProc;
        String message;
        if (info.extensionHandler)
        {
            message = "Created extension (" + info.callType + ") handler for event '" + info.eventName //$NON-NLS-1$ //$NON-NLS-2$
                + "' on " + location + ". Add the BSL procedure '" + effectiveProc //$NON-NLS-1$ //$NON-NLS-2$
                + "' to the extension form module via write_module_source."; //$NON-NLS-1$
        }
        else
        {
            message = "Created handler for event '" + info.eventName + "' on " + location; //$NON-NLS-1$ //$NON-NLS-2$
        }
        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, VAL_CREATED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(info.normFqn)) //$NON-NLS-1$
            .put("kind", info.createdKind != null ? info.createdKind : "EventHandler") //$NON-NLS-1$ //$NON-NLS-2$
            .put("name", info.eventName) //$NON-NLS-1$
            .put(KEY_PERSISTED, info.persisted)
            .put(McpKeys.MESSAGE, message);
        if (info.extensionHandler)
        {
            result.put(KEY_CALL_TYPE, info.callType);
        }
        return result.toJson();
    }
}
