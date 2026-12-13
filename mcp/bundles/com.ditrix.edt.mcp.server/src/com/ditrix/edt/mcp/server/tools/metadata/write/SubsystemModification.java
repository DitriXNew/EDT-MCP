/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.MSG_IS_A;

import java.util.List;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModificationRequest.ModifyArgs;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModifyMetadataService.WriteProject;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.ReferenceMembershipWriter;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;
import com.google.gson.JsonObject;

final class SubsystemModification
{
    private final ModifyMetadataService service;

    SubsystemModification(ModifyMetadataService service)
    {
        this.service = service;
    }

    /**
     * Dispatches a SUBSYSTEM-content payload (content[] on a Subsystem FQN, possibly NESTED - e.g.
     * 'Subsystem.Sales.Subsystem.Orders') BEFORE the generic single-segment resolver: a subsystem's
     * content list is edited through its own membership surface, and the shared
     * SubsystemUtils.resolveByFqn is the only resolver that walks a nested (and bilingual) subsystem
     * path. Scoped to a content payload so a subsystem FQN carrying only 'properties' still takes
     * the normal generic-property path (its 'content' generic property still REPLACES the whole
     * list; the content[] payload here ADDS / REMOVES one member). Returns {@code null} when the
     * request is not a subsystem content change, so the caller continues down the normal path.
     * Extracted verbatim from {@link ModifyMetadataService#executeOnUiThread}.
     */
    String dispatchContent(WriteProject ctx, String normFqn, ModifyArgs args)
    {
        if (!args.hasContentPayload || !SubsystemUtils.isSubsystemTypeToken(firstToken(normFqn)))
        {
            return null;
        }
        if (HostKind.current() == HostKind.HEADLESS)
        {
            return WriteProject.prepareWrite(ctx.project, () -> {
                WriteProject current = service.resolveWriteProject(args.projectName, normFqn);
                if (current.hasError()) return () -> current.error;
                Subsystem subsystem = SubsystemUtils.resolveByFqn(current.config, normFqn);
                if (subsystem == null) return () -> ToolResult.error(SubsystemUtils.notFoundMessage(args.fqn)).toJson();
                String dropped = AdoptedPropertyRouter.refusalIfDropped(subsystem, MembershipModification.membershipList(subsystem), normFqn,
                    current.project, current.platformVersion());
                if (dropped != null) return () -> dropped;
                return prepareSubsystemContent(current, normFqn, subsystem, args.properties, args.content, args.hasRolePayload);
            });
        }
        Subsystem subsystem = WriteProject.readPreparation(ctx.project, () -> SubsystemUtils.resolveByFqn(ctx.config, normFqn));
        if (subsystem == null)
        {
            return ToolResult.error(SubsystemUtils.notFoundMessage(args.fqn)).toJson();
        }
        // EDT's adopter marks an adopted subsystem's content Extended and EDT's .mdo writer then keeps the list, so
        // this refuses only a content state of None (issues #709 / #710).
        String dropped = WriteProject.readPreparation(ctx.project, () -> AdoptedPropertyRouter.refusalIfDropped(subsystem, MembershipModification.membershipList(subsystem), normFqn,
            ctx.project, ctx.platformVersion()));
        if (dropped != null)
        {
            return dropped;
        }
        return modifySubsystemContent(ctx, normFqn, subsystem, args.properties, args.content,
            args.hasRolePayload);
    }

    /**
     * Modifies a SUBSYSTEM's content list (the {@code content[]} payload) via
     * {@link ReferenceMembershipWriter} with {@link ReferenceMembershipWriter.Kind#SUBSYSTEM_CONTENT}:
     * attaches / detaches a top-level configuration object (a PLAIN reference, no per-entry flag) in the
     * subsystem's {@code <content>} list. A subsystem's content is edited through this dedicated surface,
     * not the generic property bag (the generic {@code content} property REPLACES the whole list; this
     * ADDS / REMOVES one member idempotently), so mixing the content payload with a generic
     * {@code properties} change - or with a Role payload ({@code rights} / {@code templates} /
     * {@code roleProperties}, which is valid only for a Role FQN) - in the same call is refused (the same
     * policy the Role rights / CommonAttribute content / Catalog owners branches enforce, so a sibling
     * payload is never silently dropped while the tool reports success). The writer mutates only through
     * the BM write boundary; this branch then force-exports the Subsystem's OWN top-object FQN OUTSIDE the
     * writer, once, after the write has committed.
     *
     * <p>The export target is derived from the RESOLVED subsystem's OWN BM identity
     * ({@code bmGetFqn()}), NOT the caller-supplied {@code normFqn}:
     * {@link MetadataTypeUtils#normalizeFqn} canonicalizes only the LEADING type token, so a nested
     * subsystem addressed with a Russian type token in a non-leading segment (e.g.
     * {@code Subsystem.Sales.Подсистема.Orders}) resolves + writes correctly in memory yet yields a
     * non-canonical FQN that {@code forceExport} - keyed by the all-English canonical FQN
     * ({@code Subsystem.Sales.Subsystem.Orders}) - cannot match, silently discarding the committed change
     * on the next refresh. Reading the resolved subsystem's own {@code bmGetFqn()} yields that canonical
     * English-token FQN regardless of how the caller addressed it (English or Russian, top-level or
     * nested).</p>
     *
     * <p>A subsystem - top-level OR nested - is ALWAYS its own BM top object: {@code Subsystem.getSubsystems()}
     * is a plain REFERENCE list (not a containment list) and the parent link is the settable
     * {@code parentSubsystem} reference, so every subsystem is the root of its own resource with its own
     * {@code .mdo} (a nested child at {@code src/Subsystems/<Parent>/Subsystems/<Child>/<Child>.mdo}) and its
     * own canonical FQN. The content change lives in that same {@code .mdo}, so force-exporting the
     * subsystem's own FQN drains it - a nested child's OWN file, not an ancestor's. The
     * {@code bmIsTop()} guard makes this fail LOUD (an honest error, nothing written) in the
     * model-invariant-violating event a subsystem were ever NOT a top object, so {@code persisted} is never
     * a false {@code true} over an ancestor {@code .mdo} while the child's own file goes unwritten
     * ({@code bmGetFqn()} is legal only on a top object).</p>
     */
    private String modifySubsystemContent(WriteProject ctx, String normFqn, Subsystem subsystem,
        List<JsonObject> properties, List<JsonObject> content, boolean hasRolePayload)
    {
        return prepareSubsystemContent(ctx, normFqn, subsystem, properties, content, hasRolePayload).get();
    }

    private java.util.function.Supplier<String> prepareSubsystemContent(WriteProject ctx, String normFqn, Subsystem subsystem,
        List<JsonObject> properties, List<JsonObject> content, boolean hasRolePayload)
    {
        String subsystemKind = subsystem.eClass().getName();
        // A Role payload on a Subsystem FQN is refused before anything is applied (a Subsystem is not a
        // Role), mirroring dispatchRolePayload: the sibling payload must never be silently dropped while
        // the content change reports success.
        if (hasRolePayload)
        {
            return () -> ToolResult.error("'rights' / 'templates' / 'roleProperties' are only valid for a " //$NON-NLS-1$
                + "Role FQN; '" + normFqn + MSG_IS_A + subsystemKind + ". Use " //$NON-NLS-1$ //$NON-NLS-2$
                + "'content' to edit the subsystem's content objects, or address a Role.<Name>.").toJson(); //$NON-NLS-1$
        }
        if (!properties.isEmpty())
        {
            return () -> ToolResult.error("A subsystem content change ('content') cannot be combined with a " //$NON-NLS-1$
                + "generic 'properties' change in one call. Set the subsystem's own properties " //$NON-NLS-1$
                + "(comment / synonym) separately.").toJson(); //$NON-NLS-1$
        }

        // The resolved subsystem's OWN canonical (all-English) FQN is the force-export key. A subsystem -
        // top-level OR nested - is ALWAYS its own BM top object: Subsystem.getSubsystems() is a plain
        // REFERENCE list (NOT containment) and the parent link is the settable parentSubsystem reference,
        // so every subsystem is the root of its own resource with its own .mdo and its own canonical FQN,
        // where its content change lives. Reading bmGetFqn() on the subsystem itself - rather than reusing
        // normFqn, which normalizeFqn canonicalizes only in its leading token - keeps a nested subsystem
        // addressed with a Russian type token in a non-leading segment exportable (otherwise forceExport
        // cannot match the mixed-language FQN and the committed change is never drained to the .mdo).
        // Captured up front (a safe BM identity read), before the write transaction, mirroring how
        // ReferenceMembershipWriter.apply captures bmGetId(). The bmIsTop() guard makes this fail LOUD - an
        // honest error, nothing written - in the impossible event a subsystem were ever NOT a top object,
        // so persisted is never a false true over an ancestor .mdo while the child's own file goes
        // unwritten (bmGetFqn() is legal only on a top object).
        IBmObject subsystemBm = (IBmObject)subsystem;
        if (!subsystemBm.bmIsTop())
        {
            return () -> ToolResult.error("Cannot resolve the on-disk file to export for subsystem '" //$NON-NLS-1$
                + normFqn + "': it is not an independent top-level metadata object. A subsystem is always " //$NON-NLS-1$
                + "its own object, so this should not happen; report it with the subsystem FQN.").toJson(); //$NON-NLS-1$
        }
        String exportFqn = subsystemBm.bmGetFqn();

        return () -> {
            ReferenceMembershipWriter.Result result = HostKind.current() == HostKind.HEADLESS
                ? ReferenceMembershipWriter.apply(ctx.project, normFqn, content, ReferenceMembershipWriter.Kind.SUBSYSTEM_CONTENT)
                : ReferenceMembershipWriter.apply(ctx.project, ctx.config, subsystem, content, ReferenceMembershipWriter.Kind.SUBSYSTEM_CONTENT);
            if (result.hasError())
            {
                return result.error;
            }

            // The content list lives inside the Subsystem's own .mdo (a nested subsystem has its own .mdo),
            // so exporting the resolved subsystem's canonical top-object FQN once drains the change to disk.
            boolean persisted = BmTransactions.forceExportToDisk(ctx.project, exportFqn);

            return MembershipWrite.buildMembershipResult(normFqn, "subsystem", ModifyMetadataService.KEY_CONTENT, result, persisted); //$NON-NLS-1$
        };
    }

    /**
     * The first dot-delimited token of an FQN (its type token, e.g. {@code Subsystem} in
     * {@code Subsystem.Sales.Subsystem.Orders}), or the whole string when there is no dot. Pure helper
     * used to scope the early subsystem-content path by its type token, before the generic resolver runs.
     */
    private static String firstToken(String normFqn)
    {
        int dot = normFqn.indexOf('.');
        return dot < 0 ? normFqn : normFqn.substring(0, dot);
    }
}
