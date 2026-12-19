/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.*;
import static com.ditrix.edt.mcp.server.tools.metadata.write.CreationModel.BmContext;

import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

import org.eclipse.emf.ecore.EClass;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.model.IModelObjectFactory;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.Session;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.ExternalObjectRoots;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;

/** Guards external root names, rechecks them in the transaction and attaches the root. */
public final class CreateExternalRoot
{
    private final Session session;

    CreateExternalRoot(Session session)
    {
        this.session = session;
    }

    /**
     * The "name is not a 1C identifier" refusal. One text, one place: it is the same verdict
     * whichever create branch reaches it.
     *
     * @param name the rejected name
     * @return the ready-to-return JSON error
     */
    /**
     * The root EClass when {@code normFqn} is a two-segment {@code ExternalDataProcessor.<Name>} /
     * {@code ExternalReport.<Name>} addressed at an external-objects project (type token in either
     * language).
     *
     * @param externalObjects whether the project is an external-objects project
     * @param normFqn the normalized FQN
     * @return the root EClass, or {@code null} when this is not a new-root address
     */
    public static EClass externalRootEClass(boolean externalObjects, String normFqn)
    {
        if (!externalObjects || normFqn == null)
        {
            return null;
        }
        String[] parts = normFqn.split("\\.", -1); //$NON-NLS-1$
        return parts.length == 2 ? ExternalObjectRoots.rootEClass(parts[0]) : null;
    }

    /**
     * Creates a new ROOT ({@code ExternalDataProcessor} / {@code ExternalReport}) in an existing
     * external-objects project, the way EDT's "New" wizard does: the project-aware factory builds
     * the default content, the root is attached under its standalone FQN, and the project picks it
     * up from the attach event. There is no Configuration here, so only the root's own file is
     * exported.
     *
     * @param ctx the resolved external-objects project
     * @param normFqn the normalized two-segment FQN
     * @param eClass the root EClass the FQN's type token names
     * @return the create-result JSON (success or a ready-to-return error)
     */
    Supplier<String> createExternalRoot(ResolvedProject ctx, String projectName, String normFqn, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        EClass eClass, Props props, boolean expectedNotExists, MdNameNormalizer.Report normReport)
    {
        final String name = normFqn.substring(normFqn.indexOf('.') + 1);
        if (!CreationNames.isValidIdentifier(name))
        {
            return () -> CreationNames.invalidNameError(name);
        }
        String clash = externalRootNameClash(ctx.scope.allExternalObjects(), eClass, name, normFqn,
            projectName, expectedNotExists);
        if (clash != null)
        {
            return () -> clash;
        }

        final String synonymLanguage;
        try
        {
            synonymLanguage = ctx.scope.resolveSynonymLanguage(props.synonym, props.language,
                "the synonym"); //$NON-NLS-1$
        }
        catch (IllegalArgumentException e)
        {
            return () -> ToolResult.error(e.getMessage()).toJson();
        }

        BmContext bm = CreationModel.resolveBmContext(ctx.project, projectName);
        if (bm.hasError())
        {
            return () -> bm.error;
        }
        return planExternalRoot(ctx, projectName, normFqn, expectedNotExists, normReport,
            new NewRoot(eClass, name, props, synonymLanguage), bm);
    }

    /** The root to attach: its type, its name, its scalar properties and the synonym's language. */
    private record NewRoot(EClass eClass, String name, Props props, String synonymLanguage)
    {
    }

    private Supplier<String> planExternalRoot(ResolvedProject ctx, String projectName, String normFqn,
        boolean expectedNotExists, MdNameNormalizer.Report normReport, NewRoot root, BmContext bm)
    {
        final EClass eClass = root.eClass();
        final String name = root.name();
        final Props props = root.props();
        final String synonymLanguage = root.synonymLanguage();
        final IModelObjectFactory factory = bm.factory;
        final IV8Project v8Project = bm.v8Project;
        final String rootFqn = eClass.getName() + "." + name; //$NON-NLS-1$
        List<String> preparedMissing = HostKind.current() == HostKind.HEADLESS && synonymLanguage != null
            ? ctx.scope.localesMissing(Collections.singletonList(synonymLanguage)) : null;
        boolean preparedUnused = HostKind.current() == HostKind.HEADLESS && ctx.scope.isDeclaredButUnused(synonymLanguage);
        return () -> {
            try
            {
                BmTransactions.<Void>write(bm.bmModel, "CreateExternalObjectRoot", (tx, pm) -> //$NON-NLS-1$
                {
                    return attachExternalRoot(tx, factory, v8Project, root, rootFqn);
                });
            }
            catch (Exception e)
            {
                return externalRootFailure(e, eClass, normFqn, projectName, expectedNotExists);
            }

            boolean persisted = BmTransactions.forceExportToDisk(ctx.project, Collections.singletonList(rootFqn));
            List<String> localesMissing;
            if (synonymLanguage == null)
            {
                localesMissing = null;
            }
            else
            {
                localesMissing = HostKind.current() == HostKind.HEADLESS ? preparedMissing
                    : ctx.scope.localesMissing(Collections.singletonList(synonymLanguage));
            }
            return session.created(new SuccessInfo(rootFqn, eClass, name, persisted, props, synonymLanguage,
                localesMissing, HostKind.current() == HostKind.HEADLESS ? preparedUnused
                    : ctx.scope.isDeclaredButUnused(synonymLanguage), null, normReport));
        };
    }

    private static Void attachExternalRoot(IBmTransaction tx, IModelObjectFactory factory, IV8Project v8Project,
        NewRoot newRoot, String rootFqn)
    {
        EClass eClass = newRoot.eClass();
        String name = newRoot.name();
        // Re-checked under the write lock: the project's root registry above may lag a commit
        // (EDT 2026.1 updates it asynchronously), and the attach only rejects the exact FQN.
        String taken = takenRootFqn(tx, name);
        if (taken != null)
        {
            throw new RootNameTakenException(taken);
        }
        MdObject root = ExternalObjectRoots.newRoot(factory, eClass, name, v8Project);
        if (root == null)
        {
            throw new IllegalStateException("the EDT factory cannot create a '" + eClass.getName() //$NON-NLS-1$
                + "' object"); //$NON-NLS-1$
        }
        CreationFeatures.applyScalarProps(root, newRoot.props(), newRoot.synonymLanguage());
        tx.attachTopObject((IBmObject)root, rootFqn);
        factory.fillDefaultReferences(root);
        return null;
    }

    private static String externalRootFailure(Exception e, EClass eClass, String normFqn,
        String projectName, boolean expectedNotExists)
    {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause())
        {
            if (t instanceof RootNameTakenException)
            {
                return rootClashError(((RootNameTakenException)t).takenFqn, eClass, normFqn,
                    projectName, expectedNotExists);
            }
        }
        Log.error("Error creating external object root", e); //$NON-NLS-1$
        return ToolResult.error("Failed to create object: " + Session.failure(e)).toJson(); //$NON-NLS-1$
    }

    /**
     * The refusal when {@code name} is already taken by a root of the project. EDT's own wizard
     * forbids a name any root already has, whatever its type and case, so this does too.
     *
     * @param roots the project's current roots
     * @return the ready-to-return JSON error, or {@code null} when the name is free
     */
    public static String externalRootNameClash(java.util.Collection<? extends MdObject> roots, EClass eClass,
        String name, String normFqn, String projectName, boolean expectedNotExists)
    {
        for (MdObject existing : roots)
        {
            if (existing != null && name.equalsIgnoreCase(existing.getName()))
            {
                return rootClashError(existing.eClass().getName() + "." + existing.getName(), eClass, //$NON-NLS-1$
                    normFqn, projectName, expectedNotExists);
            }
        }
        return null;
    }

    /**
     * The committed root top object already holding {@code name} (either root type, any case), read
     * from the write transaction itself so the check and the attach are atomic.
     *
     * @return that root's FQN, or {@code null} when the name is free
     */
    public static String takenRootFqn(IBmTransaction tx, String name)
    {
        for (EClass rootType : new EClass[] { MdClassPackage.Literals.EXTERNAL_DATA_PROCESSOR,
            MdClassPackage.Literals.EXTERNAL_REPORT })
        {
            java.util.Iterator<IBmObject> hits =
                tx.getTopObjectsByFqnIgnoreCase(rootType.getName() + "." + name); //$NON-NLS-1$
            if (hits != null && hits.hasNext())
            {
                IBmObject hit = hits.next();
                String fqn = hit == null ? null : hit.bmGetFqn();
                return fqn != null ? fqn : rootType.getName() + "." + name; //$NON-NLS-1$
            }
        }
        return null;
    }

    /** The name-clash refusal for an existing root {@code existingFqn} ({@code Type.Name}). */
    private static String rootClashError(String existingFqn, EClass eClass, String normFqn,
        String projectName, boolean expectedNotExists)
    {
        if (existingFqn.startsWith(eClass.getName() + ".")) //$NON-NLS-1$
        {
            return CreationNames.duplicateError(normFqn, expectedNotExists);
        }
        return ToolResult.error("Project '" + projectName + "' already has " + existingFqn //$NON-NLS-1$ //$NON-NLS-2$
            + ": the roots of one external-objects project need distinct names whatever their " //$NON-NLS-1$
            + "type. Choose another name for the new " + eClass.getName() + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Carries a root-name clash found inside the write transaction out of the BM task. */
    private static final class RootNameTakenException extends RuntimeException
    {
        private static final long serialVersionUID = 1L;
        final String takenFqn;

        RootNameTakenException(String takenFqn)
        {
            super("An external-objects root named like the new one already exists: " + takenFqn); //$NON-NLS-1$
            this.takenFqn = takenFqn;
        }
    }
}
