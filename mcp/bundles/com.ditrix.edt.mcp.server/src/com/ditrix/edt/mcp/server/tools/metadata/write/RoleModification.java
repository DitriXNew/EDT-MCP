/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.MSG_IS_A;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModifyMetadataService.WriteProject;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.RoleRightsWriter;
import com.google.gson.JsonObject;

public final class RoleModification
{
    private RoleModification() { }

    /**
     * Dispatches a ROLE payload ('rights' / 'templates' / 'roleProperties'): a Role FQN carrying the
     * payload goes to {@link #modifyRoleRights} (the access-rights surface, not the generic property
     * bag; the mutation runs through the EDT-native rights tasks + a forceExport draining the sibling
     * Rights.rights sub-resource); the same payload on a NON-Role FQN is refused (it must not fall
     * through to the generic property path, which - with an empty 'properties' - would apply nothing yet
     * report a false success and silently drop the payload). Returns {@code null} when there is NO role
     * payload, so the caller continues to the content / generic path. Extracted verbatim from
     * {@link ModifyMetadataService#executeOnUiThread}.
     */
    static String dispatchRolePayload(WriteProject ctx, String normFqn, MdObject target, // NOSONAR cohesive role-payload dispatch helper extracted verbatim; the rights/templates/properties params forward as-is to modifyRoleRights
        List<JsonObject> properties, List<JsonObject> rolePayloadRights,
        List<JsonObject> rolePayloadTemplates, JsonObject roleProperties, boolean hasRolePayload)
    {
        if (target instanceof Role && hasRolePayload)
        {
            return modifyRoleRights(ctx, normFqn, (Role)target, properties, rolePayloadRights,
                rolePayloadTemplates, roleProperties);
        }
        if (hasRolePayload)
        {
            return ToolResult.error("'rights' / 'templates' / 'roleProperties' are only valid for a " //$NON-NLS-1$
                + "Role FQN; '" + normFqn + MSG_IS_A + target.eClass().getName() + ". Use " //$NON-NLS-1$ //$NON-NLS-2$
                + "'properties' for its generic properties, or address a Role.<Name>.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Modifies a ROLE's access rights (the {@code rights} / {@code templates} / {@code roleProperties}
     * payload) via {@link RoleRightsWriter}. A role is modified through its rights surface, not the
     * generic property bag, so mixing the role payload with a generic {@code properties} change in the
     * same call is refused (the same policy the move / handler / command form branches enforce). The
     * writer mutates only through the EDT-native rights tasks; this branch then force-exports BOTH the
     * Role FQN AND the {@code RoleDescription}'s own top-object FQN, OUTSIDE the writer, because the
     * rights matrix lives in its OWN BM resource ({@code Rights.rights}) that the role FQN alone does
     * not drain.
     * <p>
     * That second FQN is NOT resolved here: the writer reports it as {@link RoleRightsWriter.Result#rightsFqn},
     * produced inside the same write boundary that registered the description as a BM top object. It has
     * to come from there - a description this call has just attached has no readable {@code bmGetFqn()}
     * within its own transaction, so asking the object for its FQN afterwards returned {@code null} for
     * exactly the freshly created role that issue #452 is about.
     * <p>
     * A REFUSED apply is force-exported too - when the writer reports that it WROTE, which is a
     * different question from whether it can name the rights resource. The writer resolves the
     * payload before bootstrapping the rights model, then applies native tasks one at a time.
     * A task failure can leave committed work behind. The export is what drains that work, and it is also how
     * this call DECLARES the project it wrote in (issue #408: {@code WriteScope} is recorded by the
     * export submission), so returning the error without it would let a call that changed the model
     * claim it changed nothing.
     */
    static String modifyRoleRights(WriteProject ctx, String normFqn, Role role,
        List<JsonObject> properties, List<JsonObject> rights, List<JsonObject> templates,
        JsonObject roleProperties)
    {
        if (!properties.isEmpty())
        {
            return ToolResult.error("A role rights change ('rights' / 'templates' / 'roleProperties') " //$NON-NLS-1$
                + "cannot be combined with a generic 'properties' change in one call. Set the role's " //$NON-NLS-1$
                + "own properties (comment / synonym) separately.").toJson(); //$NON-NLS-1$
        }

        RoleRightsWriter.Result result =
            HostKind.current() == HostKind.HEADLESS
                ? RoleRightsWriter.apply(ctx.project, normFqn, rights, templates, roleProperties)
                : RoleRightsWriter.apply(ctx.project, ctx.config, role, rights, templates, roleProperties);

        // The rights matrix (the Rights.rights file) is a SEPARATE BM resource from Role.mdo: the
        // RoleDescription is its own top BM object (its impl extends com._1c.g5.v8.bm.core.BmObject)
        // with its own EClass-keyed exporter (RightsExporter supports ROLE_DESCRIPTION). Exporting only
        // the role FQN drains Role.mdo but never Rights.rights, so force-export its OWN FQN too.
        // The writer carries that FQN out of the boundary that registered the description (issue #452);
        // 'persisted' stays honest: true only when the writer reported one AND the export succeeded.
        String rightsFqn = result.rightsFqn;
        List<String> exportFqns = new ArrayList<>();
        exportFqns.add(normFqn);
        if (rightsFqn != null && !rightsFqn.equals(normFqn))
        {
            exportFqns.add(rightsFqn);
        }
        if (result.hasError())
        {
            // A refusal is not the same as "nothing happened", and the two questions it raises are
            // SEPARATE. Whether to export at all is answered by rightsModelWritten - the writer says
            // whether one of its commits already landed (the bootstrap attaching the rights model, or
            // an entry applied before the failing one). What to export it UNDER is answered by
            // rightsFqn, and a missing FQN only costs the Rights.rights leg: the role FQN is still
            // submitted, because that submission is what records the project in this call's
            // WriteScope (issue #408) - without it a call that mutated the model would be declaring
            // that it changed nothing. Gating on the FQN conflated the two and skipped both the drain
            // and the declaration whenever the generator could not name an already-registered rights
            // model.
            if (result.rightsModelWritten)
            {
                BmTransactions.forceExportToDisk(ctx.project, exportFqns);
            }
            return result.error;
        }

        // An idempotent template add must not submit an export or declare a model write.
        boolean exported = result.rightsModelWritten && BmTransactions.forceExportToDisk(ctx.project, exportFqns);
        boolean persisted = exported && rightsFqn != null;

        return roleRightsSuccess(normFqn, result.rights, result.templates, result.roleProperties, persisted);
    }

    /** Builds the Role branch's success envelope after applying and exporting its rights. */
    public static String roleRightsSuccess(String normFqn, int rights, int templates, int roleProperties,
        boolean persisted)
    {
        JsonObject applied = new JsonObject();
        applied.addProperty(ModifyMetadataService.KEY_RIGHTS, rights);
        applied.addProperty(ModifyMetadataService.KEY_TEMPLATES, templates);
        applied.addProperty(ModifyMetadataService.KEY_ROLE_PROPERTIES, roleProperties);
        return ToolResult.success()
            .put(McpKeys.ACTION, ModifyMetadataService.VAL_MODIFIED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put(ModifyMetadataService.KEY_APPLIED, applied)
            .put(ModifyMetadataService.KEY_PERSISTED, persisted)
            .put(McpKeys.MESSAGE, "Modified role " + MetadataTypeUtils.toCanonicalEnglishFqn(normFqn) + " (rights: " + rights //$NON-NLS-1$ //$NON-NLS-2$
                + ", templates: " + templates + ", roleProperties: " + roleProperties //$NON-NLS-1$ //$NON-NLS-2$
                + ")") //$NON-NLS-1$
            .toJson();
    }
}
