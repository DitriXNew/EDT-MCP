// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.clientwindow;

import java.net.URL;
import java.util.List;
import java.util.Optional;

import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com._1c.g5.v8.dt.common.HttpUtil;
import com._1c.g5.v8.dt.debug.core.model.IRuntimeDebugClientTarget;
import com._1c.g5.v8.dt.debug.core.model.IRuntimeDebugClientTargetManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAccessManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseReferences;
import com._1c.g5.v8.dt.platform.services.core.runtimes.environments.IResolvableRuntimeInstallation;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.IDesignerSessionThickClientLauncher;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.ILaunchableRuntimeComponent;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.IRuntimeComponentManager;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.IRuntimeComponentTypes;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.IThickClientLauncher;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.RuntimeExecutionArguments;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.services.model.InfobaseType;
import com._1c.g5.v8.dt.platform.services.model.RuntimeInstallation;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.PlatformServicesSupport;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationAttributeRepository;

/** Resolves and attaches the local or remote debug target before starting a client. */
final class EdtClientAttachment
{
    /** The resolved runtime installation, infobase and component manager the debug target is built from. */
    record AttachRuntime(IResolvableRuntimeInstallation installation, InfobaseReference infobase,
        IRuntimeComponentManager components)
    {
    }

    private EdtClientAttachment() { }

    private static final String DEBUG = "com._1c.g5.v8.dt.debug.core.ATTR_";

    /** {@code IApplicationAttributeRepository.getAttribute} never returns null (its contract); a failure is empty. */
    private static Optional<String> storedApplicationPort(IApplication application)
    {
        try
        {
            return PlatformServicesSupport.resolve(IApplicationAttributeRepository.class).getAttribute(application, "port"); //$NON-NLS-1$
        }
        catch (Exception unavailable)
        {
            return Optional.empty();
        }
    }

    static void attach(ILaunchConfiguration config, ILaunch launch, IApplication application, AttachRuntime runtime,
        RuntimeExecutionArguments arguments, URL preparedUrl) throws Exception
    {
        Object service = EdtAccess.applications().getRuntimeDebugClientTargetManager();
        if (!(service instanceof IRuntimeDebugClientTargetManager targets))
        {
            throw new IllegalStateException("EDT debug target manager is unavailable; enable the 1C debugger and retry.");
        }
        String location = config.getAttribute(DEBUG + "USE_LOCAL_DEBUG_SERVER", "AUTO");
        IRuntimeDebugClientTarget target = useLocal(preparedUrl, location, runtime.infobase())
            ? local(targets, config, launch, application, runtime.installation(), runtime.infobase())
            : remote(targets, config, launch, runtime, preparedUrl, location);
        if (target == null) { throw new IllegalStateException("EDT did not create an attach debug session; inspect the EDT debug-server configuration."); }
        launch.addDebugTarget(target);
        arguments.setDebugServerUrl(new URL(target.getDebugServerUrl()));
    }

    private static boolean useLocal(URL preparedUrl, String location, InfobaseReference infobase)
    {
        return preparedUrl == null && ("LOCAL".equals(location)
            || ("AUTO".equals(location) && infobase.getInfobaseType() == InfobaseType.FILE));
    }

    private static IRuntimeDebugClientTarget local(IRuntimeDebugClientTargetManager targets,
        ILaunchConfiguration config, ILaunch launch, IApplication application,
        IResolvableRuntimeInstallation resolvable, InfobaseReference infobase) throws Exception
    {
        RuntimeInstallation debugInstallation = resolvable.resolve(List.of(IRuntimeComponentTypes.DEBUG_SERVER), infobase.getAppArch());
        return targets.getOrCreateLocal(debugInstallation, infobase,
            EdtClientPreparation.localDebugPort(config.getAttribute(DEBUG + "DEBUG_SERVER_PORT", -1),
                () -> storedApplicationPort(application), HttpUtil::findFreePort), launch);
    }

    private static IRuntimeDebugClientTarget remote(IRuntimeDebugClientTargetManager targets,
        ILaunchConfiguration config, ILaunch launch, AttachRuntime runtime, URL preparedUrl, String location)
        throws Exception
    {
        InfobaseReference infobase = runtime.infobase();
        String preparedAlias = launch.getAttribute(LaunchConfigUtils.ATTR_DEBUG_INFOBASE_ALIAS);
        String alias = config.getAttribute(LaunchConfigUtils.ATTR_DEBUG_INFOBASE_ALIAS,
            preparedAlias != null ? preparedAlias : InfobaseReferences.getAlias(infobase));
        String url = preparedUrl != null ? preparedUrl.toString()
            : config.getAttribute(LaunchConfigUtils.ATTR_DEBUG_SERVER_URL, (String)null);
        if (preparedUrl == null && !"REMOTE".equals(location))
        {
            RuntimeInstallation thickInstallation = runtime.installation().resolve(List.of(IRuntimeComponentTypes.THICK_CLIENT), infobase.getAppArch());
            var executor = runtime.components().resolveExecutor(ILaunchableRuntimeComponent.class, IThickClientLauncher.class,
                thickInstallation, IRuntimeComponentTypes.THICK_CLIENT);
            if (!(executor.getExecutor() instanceof IDesignerSessionThickClientLauncher designer))
            {
                throw new IllegalStateException("The runtime cannot retrieve the infobase debug server URL; configure a remote debug server in EDT.");
            }
            var settings = PlatformServicesSupport.resolve(IInfobaseAccessManager.class).resolveSettings(infobase);
            var info = designer.retrieveDebugServerUrl(executor.getComponent(), infobase,
                EdtClientCommand.designArguments(infobase, settings))
                .orElseThrow(() -> new IllegalStateException("EDT found no debug server for this infobase; enable debugging on its server."));
            url = info.getServerUrl().toString();
            alias = info.getInfobaseName().orElse(alias);
        }
        return requireRemote(targets, url, alias, launch);
    }

    private static IRuntimeDebugClientTarget requireRemote(IRuntimeDebugClientTargetManager targets,
        String url, String alias, ILaunch launch) throws Exception
    {
        if (url == null || alias == null)
        {
            throw new IllegalArgumentException("Set the debug-server URL and infobase alias in the EDT launch configuration.");
        }
        return targets.getOrCreateRemote(url, alias, launch);
    }
}
