/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.ERR_NO_BM_MODEL;
import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.ERR_NO_V8_PROJECT;
import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.ERR_SERVICES_UNAVAILABLE;

import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.model.IModelObjectFactory;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MetadataAutoSort;
import com.ditrix.edt.mcp.server.utils.MetadataWriteServices;

/** Resolves the BM model, model factory and collection type for metadata creation. */
public final class CreationModel
{
    private CreationModel() {}

    static Configuration transactionConfiguration(IBmTransaction tx, long configBmId)
    {
        Configuration cfg = (Configuration)tx.getObjectById(configBmId);
        if (cfg == null)
        {
            throw new IllegalStateException("Configuration not found in transaction"); //$NON-NLS-1$
        }
        return cfg;
    }

    /**
     * Resolves the EClass of the configuration containment collection named {@code featureName},
     * or {@code null} when the feature is absent or not an EClass-typed collection. Side-effect-free.
     */
    static EClass resolveCollectionElementType(Configuration config, String featureName)
    {
        EStructuralFeature collection = config.eClass().getEStructuralFeature(featureName);
        if (collection == null || !(collection.getEType() instanceof EClass))
        {
            return null;
        }
        return (EClass)collection.getEType();
    }

    /**
     * Creates a detached TOP object through the project-aware factory overload, so the platform type
     * initializer sees the project and applies its project-dependent defaults (issue #644). Names
     * it and gives a top object that must carry a value type but got none from the factory the
     * designer's default ({@link MemberTypeDefaults#ensureMandatoryType}). A SessionParameter has no platform
     * initializer; EDT's New Session Parameter wizard gives it a variable {@code String(10)}.
     *
     * @return the new object, or {@code null} when the factory declines the type
     * @throws IllegalStateException when the object must carry a value type and the default cannot be
     *     built (no type provider); the caller's write transaction then rolls back
     */
    public static MdObject newTopObject(IModelObjectFactory factory, EClass eClass, IV8Project v8Project,
        String name, IEObjectProvider typeProvider)
    {
        MdObject created = factory.create(eClass, v8Project);
        if (created == null)
        {
            return null;
        }
        created.setName(name);
        MemberTypeDefaults.ensureMandatoryType(created, typeProvider);
        return created;
    }

    /**
     * Builds the force-export dirty list for a top-object create: the new object's FQN plus the
     * configuration FQN (which registers the object) when present. Side-effect-free.
     */
    static List<String> dirtyFqns(String normFqn, String configFqn)
    {
        java.util.List<String> dirty = new java.util.ArrayList<>();
        dirty.add(normFqn);
        if (configFqn != null && !configFqn.isEmpty())
        {
            dirty.add(configFqn);
        }
        return dirty;
    }

    /**
     * The EDT services a BM-backed create needs (the model-object factory, the BM model, the platform
     * version), or a ready-to-return JSON error when any is unavailable. Resolved once by
     * {@link #resolveBmContext} so the creation methods stay free of the repeated service-lookup
     * guards.
     */
    static final class BmContext
    {
        IModelObjectFactory factory;
        IBmModel bmModel;
        Version version;
        /** The project handed to the factory's type initializers (issue #644). */
        IV8Project v8Project;
        /** Which lists autosort keeps in order, so that a creation commits them in that order. */
        MetadataAutoSort.Settings autosort;
        /** Non-null when resolution failed: a JSON error to return verbatim. */
        String error;

        boolean hasError()
        {
            return error != null;
        }
    }

    /**
     * Resolves the model-object factory, BM model and platform version for {@code project} (named
     * {@code projectName} for error messages), or returns a holder carrying a JSON error when any
     * service is unavailable. Side-effect-free.
     */
    static BmContext resolveBmContext(IProject project, String projectName)
    {
        BmContext ctx = new BmContext();
        MetadataWriteServices shared = MetadataWriteServices.resolve(project);
        if (shared.error != null)
        {
            ctx.error = ToolResult.error(switch (shared.failure)
            {
                case SERVICES_UNAVAILABLE -> ERR_SERVICES_UNAVAILABLE;
                case PROJECT_UNAVAILABLE -> ERR_NO_V8_PROJECT + projectName;
                case MODEL_UNAVAILABLE -> ERR_NO_BM_MODEL + projectName;
            }).toJson();
            return ctx;
        }
        ctx.factory = shared.factory;
        ctx.version = shared.version;
        ctx.v8Project = shared.v8Project;
        ctx.bmModel = shared.model;
        ctx.autosort = MetadataAutoSort.forAdditions(project);
        return ctx;
    }

    /** The project's platform version best-effort, or {@code null} when EDT cannot tell yet. */
    static Version projectVersion(IProject project)
    {
        return com.ditrix.edt.mcp.server.utils.ProjectContext.platformVersion(project);
    }
}
