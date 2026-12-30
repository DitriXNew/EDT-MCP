// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.move;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;

import com.ditrix.edt.mcp.server.tools.hierarchy.CandidateModules;
import com.ditrix.edt.mcp.server.utils.AdoptedModuleState;
import com.ditrix.edt.mcp.server.utils.BslModuleAddress;
import com.ditrix.edt.mcp.server.utils.BslModuleFiles;
import com.ditrix.edt.mcp.server.utils.BslModuleModels;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.SavedModuleSource;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;

/** A search result is not authority to write a file. Check its location, EDT owner and edit rights. */
final class MoveWriteAccess
{
    static final String UNSAVED = "The module has unsaved editor changes. Save it and preview again.";

    private MoveWriteAccess()
    {
    }

    /** Reject aliases even within the project: two different module owners must not share storage. */
    static Path location(IFile file) throws java.io.IOException
    {
        var project = file.getProject();
        if (!WorkspacePaths.physicallyInside(project, file))
        {
            throw Refusals.state("The module must be a local file inside its project.");
        }
        Path path = WorkspacePaths.localPath(file.getLocation());
        Path expected = WorkspacePaths.localPath(project.getLocation()).toRealPath()
            .resolve(file.getProjectRelativePath().toOSString());
        if (!file.getParent().exists() || !path.getParent().toRealPath().resolve(path.getFileName()).equals(expected)
            || (file.exists() ? !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                : !Files.notExists(path, LinkOption.NOFOLLOW_LINKS)))
        {
            throw Refusals.state("Check the module folder in EDT. A missing folder, link or alias cannot be edited.");
        }
        return path;
    }

    static String refusal(MoveWrites.Change change)
    {
        IFile file = change.before().file();
        String reload = ProjectStateChecker.checkoutReloadErrorOrNull(file.getProject());
        if (reload != null)
        {
            return reload;
        }
        if (SavedModuleSource.dirtyForWrite(file))
        {
            return UNSAVED;
        }
        if (!change.changed())
        {
            return null;
        }
        IResource resource = file.exists() ? file : file.getParent();
        var attributes = resource.getResourceAttributes();
        if ((attributes != null && attributes.isReadOnly())
            || !Files.isWritable(WorkspacePaths.localPath(resource.getLocation())))
        {
            return "The module is read-only. Check its permissions and preview again.";
        }
        var context = ProjectContext.of(file.getProject().getName());
        return ReadToolExecution.readModel(file.getProject(), "Check BSL move permissions", () -> {
            var root = context.resolveMetadataRootInTransaction();
            if (!root.ok() || root.scope().isExternalObjects() || root.configuration() == null
                || root.configuration().eIsProxy())
            {
                return "Cannot verify the configuration that owns this module. Refresh the project and preview again.";
            }
            return inRead(file, root.scope());
        });
    }

    static String inRead(IFile file, MetadataScope scope)
    {
        BslModuleAddress address = BslModuleAddress.ofPath(BslModuleFiles.sourceRelativePath(file));
        if (address == null)
        {
            return "This file has no EDT module address. Check the project's source folders.";
        }
        BslModuleAddress owner = BslModuleAddress.resolve(scope, address.fqn(), address.kind().token());
        if (!file.equals(BslModuleFiles.resolveAddressedModuleFile(file.getProject(), owner)))
        {
            return "This file does not match the module of its EDT owner. Refresh the project and preview again.";
        }
        var module = file.exists() ? BslModuleModels.loadModuleForIndex(file) : null;
        var resources = module == null || module.eResource() == null ? null : module.eResource().getResourceSet();
        try
        {
            String locked = VendorSupportGuard.refusalForBatchModuleFile(scope, file, module);
            return locked == null ? AdoptedModuleState.refusalForBatchEdit(scope, owner) : locked;
        }
        finally
        {
            if (resources != null)
            {
                CandidateModules.unloadWalkResources(resources, Set.of());
            }
        }
    }
}
