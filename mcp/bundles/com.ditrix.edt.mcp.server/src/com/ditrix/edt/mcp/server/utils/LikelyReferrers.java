// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.common.util.URI;
import org.eclipse.xtext.naming.QualifiedName;
import org.eclipse.xtext.resource.IResourceDescription;

import com._1c.g5.v8.dt.bm.xtext.IResourceDescriptionRepository;

/**
 * The modules that use a common module by EDT's own index of the names each module uses: one lookup per
 * project, not a walk over every module. It only says where to look FIRST - the full walk still follows, so a
 * module it misses costs time and never a reference.
 */
final class LikelyReferrers
{
    private LikelyReferrers()
    {
    }

    /**
     * @param repository EDT's store of the BSL index, or {@code null} when it has none
     * @param moduleName the name of the common module
     * @param projects the projects of the search scope: each one's own copy of the module is looked up in all of them
     * @param monitor polled before and after every lookup and for every module it returns
     * @return the modules to search first, in index order
     * @throws OperationCanceledException once the monitor is cancelled
     */
    static Set<URI> of(IResourceDescriptionRepository repository, String moduleName, Collection<IProject> projects,
        IProgressMonitor monitor)
    {
        Set<URI> referrers = new LinkedHashSet<>();
        if (repository == null)
        {
            return referrers;
        }
        for (IProject owner : projects)
        {
            QualifiedName usedName = usedName(owner.getName(), moduleName);
            for (IProject project : projects)
            {
                checkCanceled(monitor);
                for (IResourceDescription module : repository.getResourceDescriptionsByImportedName(usedName, project))
                {
                    checkCanceled(monitor);
                    referrers.add(module.getURI());
                }
            }
        }
        checkCanceled(monitor);
        return referrers;
    }

    private static void checkCanceled(IProgressMonitor monitor)
    {
        if (monitor.isCanceled())
        {
            throw new OperationCanceledException();
        }
    }

    /** The name under which EDT records the use of a common module: the lower-case URI of its text, no extension. */
    static QualifiedName usedName(String projectName, String moduleName)
    {
        String path = BslModuleAddress.sourcePathOf(List.of("CommonModule", moduleName), //$NON-NLS-1$
            BslModuleAddress.Kind.MODULE);
        return QualifiedName.create(URI.createPlatformResourceURI(
            projectName + '/' + BslModuleUtils.SOURCE_FOLDER + '/' + path, true).trimFileExtension().toString()
            .toLowerCase(Locale.ROOT));
    }
}
