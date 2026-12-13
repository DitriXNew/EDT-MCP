/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormModificationRoute.FormRoute;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModificationRequest.ModifyArgs;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModificationTarget.ResolvedTarget;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModifyMetadataService.WriteProject;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyStates;
import com.ditrix.edt.mcp.server.utils.FormAddress;
import com.ditrix.edt.mcp.server.utils.FormAttributeUsage;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter;

final class ModificationDispatch
{
    private final ModifyMetadataService service;

    ModificationDispatch(ModifyMetadataService service)
    {
        this.service = service;
    }

    String dispatchModification(WriteProject ctx, ModifyArgs args, String normFqn)
    {
        // A command interface is its own top object with its own payload; the 'commands' payload is
        // refused everywhere else.
        String commandInterfaceResult = SectionCommandEdit.dispatchCommandInterface(ctx, args);
        if (commandInterfaceResult != null)
        {
            return commandInterfaceResult;
        }

        // A call that sets the control STATE of adopted properties ({name, state}) of the root or of any
        // adopted object (issues #1063 / #1062) is its own write: it changes the extension block, not a value.
        if (AdoptedPropertyStates.hasStateEntries(args.properties))
        {
            return new PropertyStateEdit(service).modifyPropertyStates(ctx, args, normFqn);
        }

        // The configuration ROOT ('Configuration', issue #741) is its own address with a fixed set of
        // settable properties; the generic resolver below has no root to offer.
        String rootResult = new ConfigurationModification(service).dispatchConfigurationRoot(ctx, args);
        if (rootResult != null)
        {
            return rootResult;
        }

        return dispatchMetadataAddress(ctx, args, normFqn);
    }

    private String dispatchMetadataAddress(WriteProject ctx, ModifyArgs args, String normFqn)
    {
        // A FQN that addresses a FORM member (item / attribute / command) is dispatched to its own
        // branch: form members live on the editable Form content model (a cross-model hop), not the
        // mdclass tree. A Role / content payload addressed to a form member is refused there.
        FormElementWriter.FormMemberRef formRef = FormMemberAddress.parse(normFqn);
        if (formRef != null)
        {
            String columnErr = FormAttributeUsage.columnAddressingError(formRef);
            if (columnErr != null)
            {
                return ToolResult.error(columnErr).toJson();
            }
            try
            {
                return new FormModification(service).dispatchFormMemberFqn(ctx, normFqn, formRef, args);
            }
            catch (MetadataNodeResolver.AmbiguousAddressException e)
            {
                // Two owners of a nested form that differ only in case: a normal tool error (#1149).
                return ToolResult.error(e.getMessage()).toJson();
            }
        }

        // A four-part OWNED-form FQN names two objects (issue #995): the form's metadata object (a
        // BasicForm in the owner's forms, written to the owner's .mdo) and its content root (the
        // form:Form object serialized in Form.form). The call is routed by its property names, the
        // rule CommonForm.Name follows below; the owned form is resolved here because the generic
        // resolver's grammar has no form step. A two-part CommonForm.Name is a top object and is
        // deliberately deferred until after mdclass resolution below.
        String formRootPath = FormMemberAddress.parseFormPath(normFqn);
        if (FormModificationRoute.shouldDispatchFormRoot(formRootPath, null, args.properties))
        {
            return modifyOwnedForm(ctx, args, normFqn, formRootPath);
        }

        return dispatchNonFormModification(ctx, args, normFqn);
    }

    private String modifyOwnedForm(WriteProject ctx, ModifyArgs args, String normFqn, String formRootPath)
    {
        boolean headless = HostKind.current() == HostKind.HEADLESS;
        FormRoute route;
        try
        {
            route = WriteProject.readPreparation(ctx.project, () -> FormModificationRoute.routeOwnedForm(ctx.preparationScope(),
                formRootPath, normFqn, args.properties,
                args.hasRolePayload || args.hasContentPayload));
        }
        catch (MetadataNodeResolver.AmbiguousAddressException e)
        {
            return ToolResult.error(e.getMessage()).toJson();
        }
        if (route.node == null)
        {
            return FormModificationRoute.formRootNotFoundError(formRootPath);
        }
        if (route.contentRoot)
        {
            return new FormModification(service).dispatchFormRootFqn(ctx, normFqn, formRootPath, args, ModifyMetadataService.OWNED_FORM_MDCLASS_DISCOVERY_HINT);
        }
        if (route.refusal != null)
        {
            return route.refusal;
        }
        FormAddress routed = FormAddress.ofPath(formRootPath);
        if (routed != null && routed.isNested())
        {
            // The metadata-object write re-navigates from the top object by name; that walk does not
            // know the owner chain of a form of an external data source Table / Cube (#1149).
            return ToolResult.error("Properties of the metadata object of a form of an external data " //$NON-NLS-1$
                + "source table, cube or dimension table (name, synonym, comment...) are not " //$NON-NLS-1$
                + "supported yet; the form's content-root properties (title, ...) and its members are. " //$NON-NLS-1$
                + ModificationTarget.NOTHING_CHANGED).toJson();
        }
        // Headless, the node is resolved again inside the write preparation (it must not leave a read).
        return new PropertyModification(service).applyGenericPropertyChanges(ctx, args.projectName, normFqn, headless ? null : route.node,
            args.properties, args.normReport);
    }

    private String dispatchNonFormModification(WriteProject ctx, ModifyArgs args, String normFqn)
    {
        // A FQN addressing a PREDEFINED item (Catalog/ChartOfCharacteristicTypes.Name.Predefined.Item)
        // is dispatched EARLY too: the predefined content is a plain EMF containment on the owner, not
        // an mdclass member collection the generic resolver below knows about (issue #293).
        PredefinedWriter.PredefinedRef predefinedRef = PredefinedWriter.parseRef(normFqn);
        if (predefinedRef != null)
        {
            return new PredefinedModification(service).dispatchPredefinedItemFqn(ctx, normFqn, predefinedRef, args);
        }

        // A SUBSYSTEM-content payload (content[] on a Subsystem FQN) is dispatched EARLY, before the
        // generic single-segment resolver (see dispatchSubsystemContentPayload); null means the
        // request is not a subsystem content change.
        String subsystemResult = service.dispatchSubsystemContentPayload(ctx.context, normFqn, args);
        if (subsystemResult != null)
        {
            return subsystemResult;
        }

        // A FQN that addresses an XDTO PACKAGE MEMBER (an ObjectType or a Property - issue #183
        // stream 1) is dispatched EARLY too: an ObjectType/Property lives on the package's lazily
        // materialized xdto.model content (a cross-model hop through a transient @ExternalProperty),
        // not the mdclass tree, so the generic single-segment resolver
        // below cannot see it (it does not know "ObjectType"/"Property" as mdclass child kinds).
        String xdtoResult = XdtoModification.dispatchXdtoMemberPayload(ctx, normFqn, args);
        if (xdtoResult != null)
        {
            return xdtoResult;
        }

        return dispatchResolvedModification(ctx, args, normFqn);
    }

    private String dispatchResolvedModification(WriteProject ctx, ModifyArgs args, String normFqn)
    {
        // Exact-first resolve with the yo-addressing fallback: create_metadata normalizes
        // 'yo'->'ye' in names by default, so a caller re-typing the original yo spelling
        // would miss the stored name — the resolver retries the normalized FQN.
        final String requestedFqn = normFqn;
        if (HostKind.current() == HostKind.HEADLESS)
            return WriteProject.prepareWrite(ctx.project, () -> planHeadlessMetadataDispatch(ctx, args, requestedFqn));
        ResolvedTarget resolvedTarget = WriteProject.readPreparation(ctx.project,
            () -> ModificationTarget.resolveModifyTarget(ctx.preparationScope(), args.fqn, requestedFqn));
        if (resolvedTarget.error != null)
        {
            return resolvedTarget.error;
        }
        normFqn = resolvedTarget.normFqn;
        MdObject target = resolvedTarget.node.object;

        // CommonForm.Name keeps the mdclass path whenever ANY requested property belongs to that
        // mdclass object. Only an all-non-mdclass property batch falls back to the content-form root;
        // the already-resolved CommonForm proves the FQN names a real common form.
        String formRootPath = FormMemberAddress.parseFormPath(normFqn);
        if (FormModificationRoute.shouldDispatchFormRoot(formRootPath, target, args.properties))
        {
            return new FormModification(service).dispatchFormRootFqn(ctx, normFqn, formRootPath, args, ModifyMetadataService.COMMON_FORM_MDCLASS_DISCOVERY_HINT);
        }

        // The payload surfaces (role / membership content) are dispatched by the
        // resolved target's kind; null means none applies and the generic path runs.
        String payloadResult = dispatchPayloads(ctx, normFqn, target, args);
        if (payloadResult != null)
        {
            return payloadResult;
        }
        // A common form's batch that also names properties its metadata object does not have.
        String mixedForm = FormModificationRoute.mixedFormLayersRefusal(normFqn, target, args.properties);
        if (mixedForm != null)
        {
            return mixedForm;
        }

        // The remaining case: a generic 'properties' change applied through the BM write boundary.
        return new PropertyModification(service).applyGenericPropertyChanges(ctx, args.projectName, normFqn, resolvedTarget.node,
            args.properties, args.normReport);
    }

    /** Select a continuation using the live target only while this single preparation read is active. */
    private java.util.function.Supplier<String> planHeadlessMetadataDispatch(WriteProject handle,
        ModifyArgs args, String requestedFqn)
    {
        WriteProject ctx = service.resolveWriteProject(args.projectName, requestedFqn);
        if (ctx.hasError()) return () -> ctx.error;
        ResolvedTarget resolved = ModificationTarget.resolveModifyTarget(ctx.scope, args.fqn, requestedFqn);
        if (resolved.error != null) return () -> resolved.error;
        String fqn = resolved.normFqn;
        MdObject target = resolved.node.object;
        String formPath = FormMemberAddress.parseFormPath(fqn);
        if (FormModificationRoute.shouldDispatchFormRoot(formPath, target, args.properties))
            return () -> new FormModification(service).dispatchFormRootFqn(handle, fqn, formPath, args, ModifyMetadataService.COMMON_FORM_MDCLASS_DISCOVERY_HINT);
        if (args.hasRolePayload)
        {
            if (!(target instanceof Role))
            {
                String refusal = RoleModification.dispatchRolePayload(ctx, fqn, target, args.properties,
                    args.rolePayloadRights, args.rolePayloadTemplates, args.roleProperties, true);
                return () -> refusal;
            }
            return () -> RoleModification.modifyRoleRights(handle, fqn, null, args.properties,
                args.rolePayloadRights, args.rolePayloadTemplates, args.roleProperties);
        }
        if (args.hasContentPayload)
        {
            return MembershipModification.planHeadlessContent(ctx, handle, fqn, target, args);
        }
        String mixedForm = FormModificationRoute.mixedFormLayersRefusal(fqn, target, args.properties);
        if (mixedForm != null) return () -> mixedForm;
        return () -> new PropertyModification(service).applyGenericPropertyChanges(handle, args.projectName, fqn, null,
            args.properties, args.normReport);
    }

    /**
     * Dispatches the payload surfaces against the resolved target, in the fixed role ->
     * membership-content order (each guard refuses its payload on a wrong-kind FQN, so a
     * sibling payload is never silently dropped). Returns the branch result, or {@code null} when no
     * payload surface applies and the generic 'properties' path should run. Extracted verbatim from
     * {@link ModifyMetadataService#executeOnUiThread}.
     */
    private String dispatchPayloads(WriteProject ctx, String normFqn, MdObject target, ModifyArgs args)
    {
        // A ROLE FQN carrying a role payload (rights / templates / roleProperties) is dispatched to the
        // rights writer; the same payload on a NON-Role FQN is refused. Returns null only when there is
        // no role payload, so the content / generic property path below still runs.
        String rolePayloadResult = RoleModification.dispatchRolePayload(ctx, normFqn, target, args.properties,
            args.rolePayloadRights, args.rolePayloadTemplates, args.roleProperties,
            args.hasRolePayload);
        if (rolePayloadResult != null)
        {
            return rolePayloadResult;
        }

        // A FQN carrying a content payload (content[]) is dispatched by the resolved object's KIND to
        // its dedicated membership writer (or refused for an unsupported kind); the branch always
        // returns.
        if (args.hasContentPayload)
        {
            return MembershipModification.dispatchContentPayload(ctx, normFqn, target, args.properties, args.content);
        }
        return null;
    }
}
