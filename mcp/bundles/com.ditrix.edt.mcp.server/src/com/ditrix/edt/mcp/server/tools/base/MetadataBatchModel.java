// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.List;
import java.util.function.Function;

import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.MetadataBatchVirtualState;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;

/** Reads the live model and distinguishes absent paths from paths the resolver cannot judge. */
final class MetadataBatchModel
{
    private MetadataBatchModel()
    {
    }

    static <T> T liveRead(IMcpTool tool, String projectName, Function<MetadataBatchVirtualState.ModelLookup, T> work)
    {
        AbstractMetadataWriteTool writer = (AbstractMetadataWriteTool)tool;
        AbstractMetadataWriteTool.ProjectContext ctx = writer.resolveProjectAndScope(projectName);
        if (ctx.hasError())
        {
            throw new IllegalStateException(MetadataChangeBatch.messageOf(ctx.error));
        }
        return AbstractMetadataWriteTool.readPreparation(ctx.project, () -> {
            MetadataScope scope = AbstractMetadataWriteTool.preparationScope(ctx);
            return work.apply((fqn, yo) -> modelHas(scope, fqn, yo));
        });
    }

    /**
     * Whether the model holds the address. {@code FALSE} only when that is certain: the top object is missing, or
     * every kind token on the path is one of the containment grammar's own ({@code childFeature}) and the path does
     * not resolve. Anything else - a top-level token that is no object type ({@code Configuration}), a kind the
     * grammar does not walk (forms, command interfaces, predefined items, XDTO members, form members), a malformed
     * address or a failed read - is {@code null}: "cannot tell", the step's own pre-flight decides. With
     * {@code normalizeYo} the address is looked up the way the step's tool does, retrying yo as ye.
     */
    static Boolean modelHas(MetadataScope scope, String fqn, boolean normalizeYo)
    {
        try
        {
            MetadataNodeResolver.MetadataNode node = normalizeYo
                ? MetadataNodeResolver.resolveExistingWithYoFallback(scope, fqn).node
                : MetadataNodeResolver.resolveExisting(scope, fqn);
            if (node != null || MetadataNodeResolver.resolveNestedSubsystem(scope, fqn, normalizeYo).node != null)
            {
                return Boolean.TRUE;
            }
            return unresolvedPath(scope, fqn, normalizeYo);
        }
        catch (RuntimeException e)
        {
            return null; // NOSONAR tri-state: null means "cannot tell"
        }
    }

    private static Boolean unresolvedPath(MetadataScope scope, String fqn, boolean normalizeYo)
    {
        String[] parts = MetadataTypeUtils.normalizeFqn(fqn).split("\\.", -1); //$NON-NLS-1$
        if (parts.length < 2 || !MetadataNodeResolver.isValidArity(parts.length))
        {
            return null; // NOSONAR tri-state: null means "cannot tell"
        }
        List<? extends com._1c.g5.v8.dt.metadata.mdclass.MdObject> tops = scope.objects(parts[0]);
        if (tops == null)
        {
            return null; // NOSONAR tri-state "cannot tell": not an object type of this root
        }
        com._1c.g5.v8.dt.metadata.mdclass.MdObject top = findTop(scope, parts[0], parts[1], normalizeYo);
        if (top == null)
        {
            return Boolean.FALSE;
        }
        org.eclipse.emf.ecore.EClass type = top.eClass();
        for (int i = 2; i + 1 < parts.length; i += 2)
        {
            org.eclipse.emf.ecore.EReference feature = MetadataNodeResolver.childFeature(type, parts[i]);
            if (feature == null)
            {
                return null; // NOSONAR tri-state "cannot tell": a kind the containment grammar does not walk
            }
            type = feature.getEReferenceType();
        }
        return Boolean.FALSE;
    }

    private static com._1c.g5.v8.dt.metadata.mdclass.MdObject findTop(MetadataScope scope, String type, String name,
        boolean normalizeYo)
    {
        com._1c.g5.v8.dt.metadata.mdclass.MdObject top = scope.findObject(type, name);
        if (top == null && normalizeYo)
        {
            String retry = MetadataNodeResolver.yoRetryFqn(name);
            if (retry != null)
            {
                top = scope.findObject(type, retry);
            }
        }
        return top;
    }
}
