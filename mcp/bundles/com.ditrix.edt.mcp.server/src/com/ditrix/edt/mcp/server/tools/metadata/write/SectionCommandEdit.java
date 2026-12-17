/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModificationRequest.ModifyArgs;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModifyMetadataService.WriteProject;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceAddress;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.ExtensionServices;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

public final class SectionCommandEdit
{
    private SectionCommandEdit() { }

    /**
     * Dispatches a command-interface FQN and the 'commands' payload, which only go together.
     * Returns {@code null} when the call is neither, so the caller continues down the normal path.
     */
    static String dispatchCommandInterface(WriteProject ctx, ModifyArgs args)
    {
        CommandInterfaceAddress address = CommandInterfaceAddress.parse(args.fqn);
        if (address == null)
        {
            return args.hasCommandsPayload ? ToolResult.error(commandsOnlyForCommandInterfaceError(args.fqn))
                .toJson() : null;
        }
        if (address.kind() == CommandInterfaceAddress.Kind.SECTIONS_PANEL)
        {
            return ToolResult.error(CommandInterfaceSupport.sectionsPanelRefusal()).toJson();
        }
        String fqn = address.canonicalFqn();
        if (!args.hasCommandsPayload)
        {
            return ToolResult.error("'" + fqn + "' is a command interface, which has no 'properties' of " //$NON-NLS-1$ //$NON-NLS-2$
                + "its own: change its commands with 'commands' = [{command, visible?, roles?, group?, " //$NON-NLS-1$
                + "after? | before?}]. get_metadata_details on the same FQN lists them.").toJson(); //$NON-NLS-1$
        }
        if (!args.properties.isEmpty() || args.hasRolePayload || args.hasContentPayload)
        {
            return ToolResult.error("'commands' cannot be combined with 'properties', a Role payload, " //$NON-NLS-1$
                + "'content' in one call. Change the command interface alone, and its owner (" //$NON-NLS-1$
                + address.ownerFqn() + ") in a separate call.").toJson(); //$NON-NLS-1$
        }
        if (ctx.scope.isExternalObjects())
        {
            return ToolResult.error("Project '" + ctx.project.getName() + "' is an external-objects " //$NON-NLS-1$ //$NON-NLS-2$
                + "project, which has no command interface. Address " + fqn //$NON-NLS-1$
                + " in the configuration project it belongs to.").toJson(); //$NON-NLS-1$
        }
        return modifyCommandInterface(ctx, address, args.commands);
    }

    /** The refusal for a 'commands' payload addressed to anything but a section's command interface. */
    public static String commandsOnlyForCommandInterfaceError(String fqn)
    {
        String why = CommandInterfaceAddress.hasCommandInterfaceTail(fqn)
            ? " only a subsystem and the configuration have a section command interface." //$NON-NLS-1$
            : " it is not a command interface address."; //$NON-NLS-1$
        return "'commands' applies only to a section's command interface - 'Subsystem.<Name>.CommandInterface' " //$NON-NLS-1$
            + "(nested: 'Subsystem.<Parent>.Subsystem.<Child>.CommandInterface') or " //$NON-NLS-1$
            + "'Configuration.MainSectionCommandInterface'. '" + fqn + "' does not qualify:" + why; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Validates the whole 'commands' batch against the section and applies it in one BM write through
     * EDT's own command interface tasks. The edit itself submits the export of every top object it changed -
     * the command interface's own file, the owner whose state it switched - as the first thing after the
     * commit ({@link CommandInterfaceSupport#edit}), so nothing this method does afterwards can leave a
     * committed change unsubmitted; a read-back that fails after that is answered as a committed write.
     */
    private static String modifyCommandInterface(WriteProject ctx, CommandInterfaceAddress address,
        List<JsonObject> entries)
    {
        IBmModelManager bmModelManager = EdtAccess.projects().getBmModelManager();
        if (bmModelManager == null)
        {
            return ToolResult.error(ModifyMetadataService.ERR_NO_BM_MANAGER).toJson();
        }
        IBmModel bmModel = BmModelResolver.resolve(ctx.project, bmModelManager).getModel();
        if (bmModel == null)
        {
            return ToolResult.error(ModifyMetadataService.ERR_NO_BM_MODEL + ctx.project.getName()).toJson();
        }
        CommandInterfaceSupport.ExtensionWrite ext = ExtensionOriginUtils.isExtensionProject(ctx.project)
            ? new CommandInterfaceSupport.ExtensionWrite(ctx.platformVersion(),
                ExtensionServices.adoptedPropertyAccess(), ExtensionServices.propertyTypeProvider())
            : null;
        CommandInterfaceSupport.EditResult edit = CommandInterfaceSupport.edit(bmModel, address, entries, ext,
            fqn -> BmTransactions.forceExportToDisk(ctx.project, fqn));
        return commandInterfaceAnswer(address.canonicalFqn(), edit);
    }

    /**
     * The answer to a 'commands' edit, for every path the edit can take. A refusal - made before the write, or
     * inside it, which rolls it back - is a plain error: nothing was changed. Every other answer carries the
     * same members ({@link #putCommandInterfaceFacts}), whether a write changed the section, only switched an
     * adopted owner's state, found nothing left to do, was never opened because there was nothing to write, or
     * committed and then could not be read back. Package-visible for tests.
     */
    public static String commandInterfaceAnswer(String fqn, CommandInterfaceSupport.EditResult edit)
    {
        if (edit.error != null)
        {
            // Set only by a refusal made before the write, or inside it: the transaction rolled back.
            return ToolResult.error(edit.error).toJson();
        }
        if (edit.readBackError != null)
        {
            return buildCommandInterfaceReadBackFailure(fqn, edit);
        }
        return buildCommandInterfaceResult(fqn, edit, edit.persisted);
    }

    /**
     * Puts the members every answer about a 'commands' edit has in common, apart from a refusal: the FQN, the
     * counts of what the plan changes, {@code persisted}, the commands whose entries asked for what the section
     * already had and, for an adopted section of an extension, the state of its owner's command interface with
     * whether this call switched it. One place for all of them, so that no path of the edit - nothing to write
     * included - can leave one out.
     */
    private static ToolResult putCommandInterfaceFacts(ToolResult result, String canonicalFqn,
        CommandInterfaceSupport.EditResult edit, boolean persisted)
    {
        CommandInterfaceSection.Plan plan = edit.plan;
        JsonObject counts = new JsonObject();
        counts.addProperty("visibility", plan.visibility().size()); //$NON-NLS-1$
        counts.addProperty("placement", plan.placement().size()); //$NON-NLS-1$
        counts.addProperty("order", plan.order().size()); //$NON-NLS-1$
        if (plan.hasMainSectionRequests())
        {
            counts.addProperty("mainSection", plan.mainSection().size()); //$NON-NLS-1$
        }
        result.put("fqn", canonicalFqn) //$NON-NLS-1$
            .put(ModifyMetadataService.KEY_COMMANDS, counts)
            .put(ModifyMetadataService.KEY_PERSISTED, persisted);
        if (!plan.unchanged().isEmpty())
        {
            JsonArray unchanged = new JsonArray();
            plan.unchanged().forEach(unchanged::add);
            result.put(ModifyMetadataService.KEY_UNCHANGED, unchanged);
        }
        if (edit.extensionState != null)
        {
            result.put(ModifyMetadataService.KEY_EXTENSION_STATE, edit.extensionState);
            result.put(ModifyMetadataService.KEY_STATE_SWITCHED, edit.stateSwitched);
        }
        return result;
    }

    /**
     * The answer to a 'commands' write that committed and submitted its exports, but whose section could not
     * be read back afterwards. It is an error, because the proof of what the section now stores is missing,
     * but one that carries {@code mutationCommitted} and says what was committed and which exports EDT took:
     * the change stands and must not be repeated blindly. Package-visible for tests.
     */
    public static String buildCommandInterfaceReadBackFailure(String fqn, CommandInterfaceSupport.EditResult edit)
    {
        String canonical = MetadataTypeUtils.toCanonicalEnglishFqn(fqn);
        List<String> accepted = new ArrayList<>();
        List<String> refused = new ArrayList<>();
        edit.exports.forEach((top, taken) -> (Boolean.TRUE.equals(taken) ? accepted : refused).add(top));
        StringBuilder message = new StringBuilder("The change to ").append(canonical) //$NON-NLS-1$
            .append(" was committed"); //$NON-NLS-1$
        if (edit.stateSwitched)
        {
            message.append(", and the section's command interface was marked Extended in ").append(edit.ownerFqn); //$NON-NLS-1$
        }
        message.append(". "); //$NON-NLS-1$
        if (!accepted.isEmpty())
        {
            message.append("Its export to disk was submitted for ").append(String.join(", ", accepted)) //$NON-NLS-1$ //$NON-NLS-2$
                .append(". "); //$NON-NLS-1$
        }
        if (!refused.isEmpty())
        {
            message.append("EDT did not accept the export of ").append(String.join(", ", refused)) //$NON-NLS-1$ //$NON-NLS-2$
                .append(": write it out with resync_to_disk. "); //$NON-NLS-1$
        }
        message.append("Only the read-back of what the section now stores failed: ").append(edit.readBackError) //$NON-NLS-1$
            .append(". Nothing was rolled back, so do not repeat the call as if it had failed: read the section ") //$NON-NLS-1$
            .append("with get_metadata_details first."); //$NON-NLS-1$
        return putCommandInterfaceFacts(ToolResult.errorAfterMutation(message.toString()), canonical, edit,
            edit.persisted).toJson();
    }

    /**
     * The success JSON of a 'commands' edit: a write, or nothing to write ({@code action: 'unchanged'}).
     * Package-visible for tests.
     */
    public static String buildCommandInterfaceResult(String fqn, CommandInterfaceSupport.EditResult edit,
        boolean persisted)
    {
        CommandInterfaceSection.Plan plan = edit.plan;
        boolean nothingChanged = plan.isEmpty() && !edit.stateSwitched;
        ToolResult result = putCommandInterfaceFacts(
            ToolResult.success().put(McpKeys.ACTION, nothingChanged ? "unchanged" : ModifyMetadataService.VAL_MODIFIED), //$NON-NLS-1$
            MetadataTypeUtils.toCanonicalEnglishFqn(fqn), edit, persisted);
        if (edit.stored != null)
        {
            result.put(ModifyMetadataService.KEY_STORED, edit.stored);
        }
        String message;
        if (plan.isEmpty() && edit.stateSwitched)
        {
            message = "Marked the command interface of " + edit.ownerFqn + " Extended: every entry requested what " //$NON-NLS-1$ //$NON-NLS-2$
                + MetadataTypeUtils.toCanonicalEnglishFqn(fqn) + " already has, but the platform ignores its " //$NON-NLS-1$
                + "settings until then"; //$NON-NLS-1$
        }
        else if (nothingChanged)
        {
            message = "Nothing to change in " + MetadataTypeUtils.toCanonicalEnglishFqn(fqn) //$NON-NLS-1$
                + ": every entry requested what the section already has"; //$NON-NLS-1$
        }
        else
        {
            message = ModifyMetadataService.MSG_MODIFIED_PREFIX + MetadataTypeUtils.toCanonicalEnglishFqn(fqn)
                + " (visibility: " + plan.visibility().size() + ", placement: " //$NON-NLS-1$ //$NON-NLS-2$
                + plan.placement().size() + ", order: " + plan.order().size() + ")" //$NON-NLS-1$ //$NON-NLS-2$
                + (edit.stateSwitched ? "; marked the section's command interface Extended in " + edit.ownerFqn : ""); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return result.put(McpKeys.MESSAGE, message).toJson();
    }
}
