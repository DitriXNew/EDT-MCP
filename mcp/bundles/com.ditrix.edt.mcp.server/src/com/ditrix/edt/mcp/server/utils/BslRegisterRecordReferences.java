/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.resource.IReferenceDescription;
import org.eclipse.xtext.resource.IResourceDescription;
import org.eclipse.xtext.resource.IResourceDescriptions;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.resource.impl.DefaultReferenceDescription;
import org.eclipse.xtext.util.IAcceptor;

import com._1c.g5.v8.dt.bsl.model.DynamicFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.FeatureAccess;
import com._1c.g5.v8.dt.bsl.model.FeatureEntry;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.bsl.resource.DynamicFeatureAccessComputer;
import com._1c.g5.v8.dt.mcore.DerivedProperty;
import com._1c.g5.v8.dt.mcore.Environmental;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.SearchDependenciesResult;

/**
 * Supplements index descriptions for direct RegisterRecords/Движения accesses. EDT can omit the
 * dynamic member when its imported-names walk stops at the static collection property. The native
 * feature computer still resolves that member to a DerivedProperty whose source is the register.
 * Only exact target URI identity confirms a reference; spelling alone never does.
 */
public final class BslRegisterRecordReferences
{
    private BslRegisterRecordReferences()
    {
        // Utility class.
    }

    /** Reads each candidate module inside its own project's BM read boundary. */
    @FunctionalInterface
    interface ModuleReader
    {
        boolean read(IProject project, URI uri, Function<Module, Boolean> scan);
    }

    /**
     * Searches the same indexed project scope as the main scan. Unknown scope or unavailable native
     * services returns false so the caller preserves known references and reports an incomplete scan.
     * The caller must invoke this only for a BasicRegister target, inside its BM read boundary.
     */
    public static boolean findReferences(IResourceServiceProvider provider, SearchDependenciesResult dependencies,
        List<URI> targets, IAcceptor<IReferenceDescription> acceptor, IProgressMonitor monitor)
    {
        DynamicFeatureAccessComputer computer = provider.get(DynamicFeatureAccessComputer.class);
        if (computer == null)
        {
            return false;
        }
        return findReferences(provider.get(IResourceDescriptions.class), dependencies, targets, acceptor,
            monitor, BslRegisterRecordReferences::readModule,
            access -> resolve(computer, access, monitor));
    }

    static boolean findReferences(IResourceDescriptions index, SearchDependenciesResult dependencies,
        List<URI> targets, IAcceptor<IReferenceDescription> acceptor, IProgressMonitor monitor,
        ModuleReader reader, Function<DynamicFeatureAccess, List<FeatureEntry>> resolver)
    {
        checkCanceled(monitor);
        if (index == null || dependencies == null || !dependencies.isDetermined() || !dependencies.isAllReady())
        {
            return false;
        }
        Iterable<IResourceDescription> descriptions = index.getAllResourceDescriptions();
        if (descriptions == null)
        {
            return false;
        }
        Set<URI> modules = new LinkedHashSet<>();
        boolean complete = true;
        for (IResourceDescription description : descriptions)
        {
            checkCanceled(monitor);
            if (description == null || description.getURI() == null)
            {
                return false;
            }
            URI uri = description.getURI();
            if (uri.isPlatformPlugin() || "v8".equalsIgnoreCase(uri.scheme())) //$NON-NLS-1$
            {
                continue;
            }
            if (!uri.isPlatformResource())
            {
                complete = false;
                continue;
            }
            if ("bsl".equalsIgnoreCase(uri.fileExtension())) //$NON-NLS-1$
            {
                modules.add(uri);
            }
        }
        Set<URI> targetSet = new LinkedHashSet<>(targets);
        for (IProject project : dependencies.getProjects())
        {
            for (URI uri : modules)
            {
                checkCanceled(monitor);
                String path = uri.toPlatformString(true);
                if (path == null || !path.startsWith("/" + project.getName() + "/")) //$NON-NLS-1$ //$NON-NLS-2$
                {
                    continue;
                }
                try
                {
                    complete &= reader.read(project, uri,
                        module -> scanModule(module, targetSet, acceptor, monitor, resolver));
                }
                catch (OperationCanceledException e)
                {
                    throw e;
                }
                catch (RuntimeException e)
                {
                    complete = false;
                    Activator.logInfo("BSL register-record scan unavailable for " + uri //$NON-NLS-1$
                        + " (" + e.getClass().getSimpleName() + ")."); //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
        }
        return complete;
    }

    private static boolean readModule(IProject project, URI uri, Function<Module, Boolean> scan)
    {
        BmModelResolver.Resolution model = BmModelResolver.resolve(project);
        if (!model.isAvailable())
        {
            return false;
        }
        return BmTransactions.read(model.getModel(), "Find register-record references", (tx, pm) -> { //$NON-NLS-1$
            String path = uri.toPlatformString(true).substring(project.getName().length() + 2);
            return scan.apply(BslModuleUtils.loadModule(project.getFile(path)));
        });
    }

    /** Exact native getLastObject sequence, with the caller's cancellation passed into resolution. */
    static List<FeatureEntry> resolve(DynamicFeatureAccessComputer computer, DynamicFeatureAccess access,
        IProgressMonitor monitor)
    {
        checkCanceled(monitor);
        Environmental environment = EcoreUtil2.getContainerOfType(access, Environmental.class);
        if (environment == null)
        {
            return null;
        }
        List<EObject> parts = new ArrayList<>(computer.dividedIntoParts(access));
        Collections.reverse(parts);
        return parts.isEmpty() ? List.of() : computer.getObjectForPartByIndex(parts, parts.size() - 1,
            environment.environments(), true, () -> monitor != null && monitor.isCanceled());
    }

    static boolean scanModule(Module module, Set<URI> targets, IAcceptor<IReferenceDescription> acceptor,
        IProgressMonitor monitor, Function<DynamicFeatureAccess, List<FeatureEntry>> resolver)
    {
        if (module == null)
        {
            return false;
        }
        boolean complete = true;
        var contents = module.eAllContents();
        while (contents.hasNext())
        {
            checkCanceled(monitor);
            EObject object = contents.next();
            if (!(object instanceof DynamicFeatureAccess access) || !isRegisterRecordAccess(access))
            {
                continue;
            }
            List<FeatureEntry> entries = resolver.apply(access);
            checkCanceled(monitor);
            if (entries == null)
            {
                complete = false;
                continue;
            }
            Set<URI> matched = new LinkedHashSet<>();
            for (FeatureEntry entry : entries)
            {
                checkCanceled(monitor);
                if (entry == null || !(entry.getFeature() instanceof DerivedProperty property)
                    || property.getSource() == null)
                {
                    continue;
                }
                URI target = EcoreUtil.getURI(property.getSource());
                if (targets.contains(target) && matched.add(target))
                {
                    acceptor.accept(new DefaultReferenceDescription(EcoreUtil.getURI(access), target,
                        null, -1, EcoreUtil.getURI(module).trimFragment()));
                }
            }
        }
        return complete;
    }

    private static boolean isRegisterRecordAccess(DynamicFeatureAccess access)
    {
        return access.getSource() instanceof FeatureAccess source
            && ("RegisterRecords".equalsIgnoreCase(source.getName()) //$NON-NLS-1$
                || "Движения".equalsIgnoreCase(source.getName())); //$NON-NLS-1$
    }

    private static void checkCanceled(IProgressMonitor monitor)
    {
        if (monitor != null && monitor.isCanceled())
        {
            throw new OperationCanceledException();
        }
    }
}
