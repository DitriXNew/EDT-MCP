/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.details;

import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.metadata.mdclass.AbstractRoleDescription;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com.ditrix.edt.mcp.server.tools.metadata.details.MetadataDetailsRead.RenderContext;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.RoleRightsReader;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;

/** Reads and renders role rights for the requested page. */
final class RoleRightsView
{
    private RoleRightsView()
    {
    }

    /**
     * Renders a Role FQN's ACCESS-RIGHTS matrix (rights values / RLS / templates / role properties)
     * followed by the ORIGIN footer. Appends the section to {@code sb}, or records a
     * {@code {fqn, reason}} row in {@code failures} when the editable rights model is unavailable.
     * Extracted verbatim from the {@code Role} branch of {@link MetadataDetailsRead#processFqn}; no behaviour change.
     */
    static void appendRoleRightsView(Role role, String fqn, StringBuilder sb, List<String[]> failures,
        RenderContext ctx)
    {
        String roleRights = renderRoleRights(ctx.bmModel, role,
            MetadataTypeUtils.normalizeFqn(fqn), ctx.full, ctx.effectiveLanguage, ctx.roleObjectOffset);
        if (roleRights == null)
        {
            failures.add(new String[] { fqn, "the role's rights model is unavailable (the BM model " //$NON-NLS-1$
                + "is not ready or the project is not yet built)" }); //$NON-NLS-1$
            return;
        }
        sb.append(roleRights);
        sb.append("\n**Origin:** ") //$NON-NLS-1$
            .append(ExtensionOriginUtils.originLabel(role.getObjectBelonging(),
                ctx.isExtensionProject, ctx.scope.isExternalObjects()))
            .append("\n"); //$NON-NLS-1$
        sb.append(VendorSupportGuard.detailsLine(role, ctx.scope));
        sb.append(MetadataDetailsView.SECTION_SEPARATOR);
    }

    /**
     * Renders a Role's access-rights matrix (rights values / RLS restrictions / RLS templates / the three
     * role-property booleans) for a Role FQN, reusing {@link RoleRightsReader}: resolve the Role live
     * inside a BM READ transaction and read its editable rights model ({@code Role.getRights()}, guarded to
     * the concrete {@code RoleDescription}), then render it to Markdown. The rights EObjects must not escape
     * the read task. Returns {@code null} when the BM model is unavailable or the Role cannot be
     * re-resolved in the transaction; a role that simply has no editable rights model still renders a
     * document (with a note), so it is NOT a failure.
     *
     * @param bmModel the (best-effort) BM model; {@code null} yields {@code null}
     * @param role the resolved Role MdObject (used only for its BM id)
     * @param normalizedFqn the normalized Role FQN, for the heading
     * @param full render every object with any right cell (true) or only the authored/non-default objects
     *            plus a summary count and pagination (false)
     * @param language the right/field-name language CODE (may be {@code null})
     * @param objectOffset the 0-based object offset into the paginated matrix (ignored in {@code full}
     *            mode); lets a caller page past the first 100 authored objects in the default view
     * @return the Markdown document, or {@code null} when the rights model is unavailable
     */
    private static String renderRoleRights(IBmModel bmModel, Role role, String normalizedFqn,
        boolean full, String language, int objectOffset)
    {
        if (bmModel == null || !(role instanceof IBmObject))
        {
            return null;
        }
        final long roleBmId = ((IBmObject)role).bmGetId();
        return BmTransactions.read(bmModel, "GetMetadataDetailsRole", (tx, monitor) -> //$NON-NLS-1$
        {
            EObject txRole = tx.getObjectById(roleBmId);
            if (!(txRole instanceof Role))
            {
                return null;
            }
            // Role.getRights() may be null or a bare AbstractRoleDescription marker; the reader guards on
            // the concrete RoleDescription and renders a note when the matrix is absent.
            AbstractRoleDescription rights = ((Role)txRole).getRights();
            return RoleRightsReader.render(normalizedFqn, rights, full, language, objectOffset);
        });
    }
}
