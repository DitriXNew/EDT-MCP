/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import static com.ditrix.edt.mcp.server.tools.git.SetBranchInfobaseTool.ACTION_ATTACH;
import static com.ditrix.edt.mcp.server.tools.git.SetBranchInfobaseTool.ACTION_DETACH;
import static com.ditrix.edt.mcp.server.tools.git.SetBranchInfobaseTool.KEY_ACTION;
import static com.ditrix.edt.mcp.server.tools.git.SetBranchInfobaseTool.KEY_BOUND;
import static com.ditrix.edt.mcp.server.tools.git.SetBranchInfobaseTool.KEY_BRANCH;
import static com.ditrix.edt.mcp.server.tools.git.SetBranchInfobaseTool.KEY_DEFAULT_INFOBASE;
import static com.ditrix.edt.mcp.server.tools.git.SetBranchInfobaseTool.KEY_INFOBASES;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Builds the success result from the binding read back after the operation. */
final class BranchBindingReport
{
    private BranchBindingReport()
    {
    }

    static String result(IInfobaseAssociationManager assocManager, IProject project, InfobaseAssociationContext ctx,
        String branch, String applicationId, boolean attach, String note)
    {
        ToolResult ok = ToolResult.success()
            .put(KEY_ACTION, attach ? ACTION_ATTACH : ACTION_DETACH)
            .put(KEY_BRANCH, branch)
            .put(McpKeys.APPLICATION_ID, applicationId);
        Map<String, Object> bound = readBack(assocManager, project, ctx);
        if (!bound.isEmpty())
        {
            ok.put(KEY_BOUND, bound);
        }
        if (note != null)
        {
            ok.put(McpKeys.MESSAGE, note);
        }
        return ok.toJson();
    }

    /**
     * Best-effort read-back of the branch context's bindings after the change -
     * proof the base is now bound (attach) or gone (detach). Any failure (manager
     * absent, {@link com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationException}) yields an empty map (the
     * caller then omits the {@code bound} key) rather than failing the
     * already-successful change.
     */
    private static Map<String, Object> readBack(IInfobaseAssociationManager assocManager, IProject project,
        InfobaseAssociationContext ctx)
    {
        try
        {
            Optional<IInfobaseAssociation> assoc = assocManager.getAssociation(project, ctx);
            List<String> names = new ArrayList<>();
            String defaultName = null;
            if (assoc.isPresent())
            {
                Collection<InfobaseReference> infobases = assoc.get().getInfobases();
                if (infobases != null)
                {
                    for (InfobaseReference ib : infobases)
                    {
                        if (ib != null)
                        {
                            names.add(ib.getName());
                        }
                    }
                }
                InfobaseReference def = assoc.get().getDefaultInfobase();
                defaultName = def != null ? def.getName() : null;
            }
            Map<String, Object> bound = new LinkedHashMap<>();
            bound.put(KEY_INFOBASES, names);
            bound.put(KEY_DEFAULT_INFOBASE, defaultName);
            return bound;
        }
        catch (RuntimeException e)
        {
            Log.error("set_branch_infobase: bindings read-back failed for project '" //$NON-NLS-1$
                + project.getName() + "'", e); //$NON-NLS-1$
            return Collections.emptyMap();
        }
    }
}
