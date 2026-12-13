// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.clientwindow;

import java.util.List;

import com._1c.g5.v8.dt.debug.core.launchconfigurations.LaunchRuntimeInstallationProvider;
import com._1c.g5.v8.dt.platform.services.core.runtimes.environments.IResolvableRuntimeInstallation;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.ILaunchableRuntimeComponent;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.IRuntimeComponentManager;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.IRuntimeComponentTypes;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.services.model.RuntimeInstallation;
import com.ditrix.edt.mcp.server.utils.PlatformServicesSupport;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.e1c.g5.dt.applications.IApplication;

/** Selects the same thin client and runtime installation for launch and debugging. */
record EdtClientRuntime(IResolvableRuntimeInstallation installation, ILaunchableRuntimeComponent client)
{
    static EdtClientRuntime resolve(ProjectContext project, IApplication application, InfobaseReference infobase,
        IRuntimeComponentManager components) throws Exception
    {
        var runtimeProvider = PlatformServicesSupport.resolve("com._1c.g5.v8.dt.debug.core",
            "com._1c.g5.v8.dt.internal.debug.core.DebugCorePlugin", LaunchRuntimeInstallationProvider.class);
        // The current EDT overload requires an ILaunchConfiguration.
        @SuppressWarnings("deprecation")
        var resolvable = runtimeProvider.getInstallation(project.project(), application)
            .orElseThrow(() -> new IllegalArgumentException("The application has no runtime installation; configure its 1C runtime in EDT."));
        RuntimeInstallation installation = resolvable.resolve(List.of(IRuntimeComponentTypes.THIN_CLIENT), infobase.getAppArch());
        var component = components.getComponent(installation, IRuntimeComponentTypes.THIN_CLIENT);
        if (!(component instanceof ILaunchableRuntimeComponent client))
        {
            throw new IllegalArgumentException("The application's runtime has no thin-client executable; install the 1C thin client.");
        }
        return new EdtClientRuntime(resolvable, client);
    }
}
