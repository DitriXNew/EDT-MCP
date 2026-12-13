/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import static com.ditrix.edt.mcp.server.tools.git.BranchDetachFailures.referencingLabel;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.utils.BranchContexts;

/** Reads visible bindings and resolves references to other contexts. */
final class BranchBindings
{
    private BranchBindings()
    {
    }

    /** The context {@code project} keeps {@code ctx} as a reference to, or {@code null} when it keeps none. */
    static InfobaseAssociationContext referenceOf(IInfobaseAssociationManager assocManager, IProject project,
        InfobaseAssociationContext ctx)
    {
        Collection<InfobaseAssociationContext> contexts = assocManager.getAssociationContexts(project);
        if (contexts != null)
        {
            for (InfobaseAssociationContext stored : contexts)
            {
                if (stored != null && stored.getReference().isPresent()
                    && ctx.getContext().equals(stored.getContext()))
                {
                    return stored.getReference().get();
                }
            }
        }
        return null;
    }

    /**
     * A stored branch reference of {@code project} that {@link BranchBindingFile#checkWholeFile} would have refused for
     * {@code ctx} - {@code ctx} kept as a reference to another branch, or another branch kept as a reference to
     * {@code ctx} - described for the re-check, or {@code null} when there is none. The plan refused on any, so
     * one found by the re-check appeared after the plan.
     */
    static String referenceChange(IInfobaseAssociationManager assocManager, IProject project,
        InfobaseAssociationContext ctx)
    {
        Collection<InfobaseAssociationContext> contexts = assocManager.getAssociationContexts(project);
        if (contexts != null)
        {
            for (InfobaseAssociationContext stored : contexts)
            {
                if (stored == null || stored.getReference().isEmpty())
                {
                    continue;
                }
                InfobaseAssociationContext referenced = stored.getReference().get();
                if (ctx.getContext().equals(stored.getContext()))
                {
                    return "its binding is now kept as a reference to branch '" //$NON-NLS-1$
                        + BranchContexts.displayName(referenced) + "'"; //$NON-NLS-1$
                }
                if (ctx.getContext().equals(referenced.getContext()))
                {
                    return "branch '" + referencingLabel(stored) //$NON-NLS-1$
                        + "' now keeps its binding as a reference to this binding"; //$NON-NLS-1$
                }
            }
        }
        return null;
    }

    /**
     * The infobases bound to {@code project} under {@code ctx}, resolved by EDT (stale entries dropped);
     * empty when none. A read failure propagates.
     */
    static List<InfobaseReference> boundInfobases(IInfobaseAssociationManager assocManager,
        IProject project, InfobaseAssociationContext ctx)
    {
        Optional<IInfobaseAssociation> association =
            Optional.ofNullable(assocManager.getAssociation(project, ctx)).flatMap(value -> value);
        List<InfobaseReference> bound = new ArrayList<>();
        if (association.isPresent() && association.get().getInfobases() != null)
        {
            for (InfobaseReference ib : association.get().getInfobases())
            {
                if (ib != null)
                {
                    bound.add(ib);
                }
            }
        }
        return bound;
    }

    static boolean containsUuid(List<InfobaseReference> bound, UUID uuid)
    {
        for (InfobaseReference ib : bound)
        {
            if (uuid.equals(ib.getUuid()))
            {
                return true;
            }
        }
        return false;
    }

    static List<String> names(List<InfobaseReference> bound)
    {
        List<String> names = new ArrayList<>();
        for (InfobaseReference ib : bound)
        {
            names.add(ib.getName());
        }
        return names;
    }
}
