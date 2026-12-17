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
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.resource.IReferenceDescription;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.resource.impl.DefaultReferenceDescription;
import org.eclipse.xtext.util.IAcceptor;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.bsl.model.DynamicFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.FeatureAccess;
import com._1c.g5.v8.dt.bsl.model.FeatureEntry;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.bsl.resource.DynamicFeatureAccessComputer;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupport;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupportProvider;
import com._1c.g5.v8.dt.mcore.DerivedProperty;
import com._1c.g5.v8.dt.mcore.Environmental;
import com._1c.g5.v8.dt.metadata.mdclass.BasicRegister;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.Document;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.wiring.ServiceAccess;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.SearchDependenciesResult;

/**
 * Supplements index descriptions for direct RegisterRecords/Движения accesses. EDT can omit the
 * dynamic member when its imported-names walk stops at the static collection property. The native
 * feature computer still resolves that member to a DerivedProperty whose source is the register.
 * Only linked document object modules are candidates; exact target URI identity confirms a reference.
 */
public final class BslRegisterRecordReferences
{
    private BslRegisterRecordReferences()
    {
        // Utility class.
    }

    /** Reads metadata and candidate modules inside their own project's BM read boundary. */
    @FunctionalInterface
    interface ProjectReader
    {
        boolean read(IProject project, BiPredicate<Configuration, IProjectFileSystemSupport> scan);
    }

    /** Loads only a selected module; invoked inside the project's BM read boundary. */
    @FunctionalInterface
    interface ModuleReader
    {
        boolean read(IProject project, URI uri, Predicate<Module> scan);
    }

    /**
     * Searches document object modules in the main scan's project scope. Unknown scope or unavailable native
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
        return findReferences(dependencies, targets, acceptor, monitor, BslRegisterRecordReferences::readProject,
            (project, uri, scan) -> scan.test(BslModuleModels.loadModule(
                project.getFile(uri.toPlatformString(true).substring(project.getName().length() + 2)))),
            access -> resolve(computer, access, monitor));
    }

    static boolean findReferences(SearchDependenciesResult dependencies,
        List<URI> targets, IAcceptor<IReferenceDescription> acceptor, IProgressMonitor monitor,
        ProjectReader projects, ModuleReader reader, Function<DynamicFeatureAccess, List<FeatureEntry>> resolver)
    {
        checkCanceled(monitor);
        if (dependencies == null || !dependencies.isDetermined() || !dependencies.isAllReady())
        {
            return false;
        }
        Set<URI> targetSet = new LinkedHashSet<>(targets);
        boolean complete = true;
        for (IProject project : dependencies.getProjects())
        {
            checkCanceled(monitor);
            try
            {
                complete &= projects.read(project, (configuration, filesystem) ->
                    scanDocuments(project, configuration, filesystem, targetSet, monitor,
                        uri -> reader.read(project, uri,
                            module -> scanModule(module, targetSet, acceptor, monitor, resolver))));
            }
            catch (OperationCanceledException e)
            {
                throw e;
            }
            catch (RuntimeException e)
            {
                complete = false;
                Log.info("BSL register-record scope unavailable for " + project.getName() //$NON-NLS-1$
                    + " (" + e.getClass().getSimpleName() + ")."); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return complete;
    }

    static boolean scanDocuments(IProject project, Configuration configuration, IProjectFileSystemSupport filesystem,
        Set<URI> targets, IProgressMonitor monitor, Predicate<URI> scan)
    {
        if (configuration == null)
        {
            return false;
        }
        Set<URI> modules = new LinkedHashSet<>();
        boolean complete = true;
        for (Document document : configuration.getDocuments())
        {
            checkCanceled(monitor);
            try
            {
                boolean relevant = false;
                for (BasicRegister register : document.getRegisterRecords())
                {
                    checkCanceled(monitor);
                    if (targets.contains(EcoreUtil.getURI(register)))
                    {
                        relevant = true;
                        break;
                    }
                }
                if (relevant)
                {
                    complete &= scanObjectModule(project, document, filesystem, modules, monitor, scan);
                }
            }
            catch (OperationCanceledException e)
            {
                throw e;
            }
            catch (RuntimeException e)
            {
                complete = false;
                Log.info("BSL register-record document scan unavailable (" //$NON-NLS-1$
                    + e.getClass().getSimpleName() + ")."); //$NON-NLS-1$
            }
        }
        return complete;
    }

    /** Scans the object module of a document that records into a target register; false when it cannot be read. */
    private static boolean scanObjectModule(IProject project, Document document, IProjectFileSystemSupport filesystem,
        Set<URI> modules, IProgressMonitor monitor, Predicate<URI> scan)
    {
        if (filesystem == null)
        {
            return false;
        }
        // Do not dereference getObjectModule(): an adopted document may expose the base module.
        IFile file = filesystem.getFile(document, MdClassPackage.Literals.BASIC_DB_OBJECT__OBJECT_MODULE);
        if (file == null || !project.equals(file.getProject()))
        {
            return false;
        }
        if (!file.exists())
        {
            return true;
        }
        URI uri = BslModuleModels.moduleUri(file);
        if (modules.add(uri))
        {
            checkCanceled(monitor);
            return scan.test(uri);
        }
        return true;
    }

    private static boolean readProject(IProject project,
        BiPredicate<Configuration, IProjectFileSystemSupport> scan)
    {
        BmModelResolver.Resolution model = BmModelResolver.resolve(project);
        if (!model.isAvailable())
        {
            return false;
        }
        return BmTransactions.read(model.getModel(), "Find register-record references", (tx, pm) -> { //$NON-NLS-1$
            var configurationProvider = EdtAccess.projects().getConfigurationProvider();
            if (configurationProvider == null)
            {
                return false;
            }
            Configuration configuration = configurationProvider.getConfiguration(project);
            if (MetadataScope.of(project, configuration).isExternalObjects())
            {
                return true;
            }
            var provider = ServiceAccess.get(IProjectFileSystemSupportProvider.class);
            return scan.test(configuration,
                provider == null ? null : provider.getProjectFileSystemSupport(project));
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
            return null; // NOSONAR null = unresolved (scan marked incomplete), empty = resolved to nothing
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
            }
            else
            {
                acceptTargets(module, access, entries, targets, acceptor, monitor);
            }
        }
        return complete;
    }

    /** Accepts one reference for each target register the resolved register-record access names. */
    private static void acceptTargets(Module module, DynamicFeatureAccess access, List<FeatureEntry> entries,
        Set<URI> targets, IAcceptor<IReferenceDescription> acceptor, IProgressMonitor monitor)
    {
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
