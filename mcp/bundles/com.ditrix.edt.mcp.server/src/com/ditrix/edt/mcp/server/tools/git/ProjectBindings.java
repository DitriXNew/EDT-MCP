// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.git;

import java.util.Collection;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationContextProvider;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;

/**
 * A project whose infobase bindings change, with EDT's services that read and write them: the association
 * manager, the current-context provider ({@code null}: a detach that needs it refuses) and the project's dependent
 * extension projects (may throw, which refuses a detach that needs them).
 */
record ProjectBindings(IInfobaseAssociationManager assocManager, IInfobaseAssociationContextProvider provider,
    Supplier<Collection<IProject>> dependents, IProject project)
{
    /** The same project and services, with no current-context provider. */
    ProjectBindings withoutProvider()
    {
        return new ProjectBindings(assocManager, null, dependents, project);
    }
}
