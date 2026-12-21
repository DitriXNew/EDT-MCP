// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.clientwindow;

import com.ditrix.edt.mcp.server.utils.LaunchApplications;
import com.ditrix.edt.mcp.server.utils.LaunchAttribution;
import java.net.URL;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAccessManager;
import com._1c.g5.v8.dt.platform.services.core.runtimes.IProcessEncodingProvider;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.IRuntimeComponentManager;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.RuntimeExecutionArguments;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.ExternalInfobaseChangesPolicy;
import com.ditrix.edt.mcp.server.utils.InfobaseAccessSupport;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.LaunchOverrides;
import com.ditrix.edt.mcp.server.utils.PlatformServicesSupport;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.LaunchUpdateDialogAutoConfirmer;
import com.ditrix.edt.mcp.server.utils.StandaloneServerPortConflictPolicy;
import com.ditrix.edt.mcp.server.utils.DebugServerTargetSupport;
import com.e1c.g5.dt.applications.ExecutionContext;

/** Resolves EDT's runtime, access, dump, update and attach services without launching its client. */
final class EdtClientPreparation
{
    private EdtClientPreparation() { }

    static EdtClientCommand.Command prepare(ILaunchConfiguration config, ILaunch launch, boolean update,
        ExternalInfobaseChangesPolicy policy, StandaloneServerPortConflictPolicy portPolicy,
        LaunchOverrides.Prepared overrides) throws Exception
    {
        String projectName = config.getAttribute(LaunchConfigUtils.ATTR_PROJECT_NAME, "");
        ProjectContext project = requireProject(projectName);
        var manager = EdtAccess.applications().getApplicationManager();
        String id = LaunchApplications.resolveDelegateApplicationId(config, projectName);
        var resolved = ApplicationSupport.resolveApplication(manager, project.project(), projectName, id,
            ApplicationSupport.LOOKUP_TIMEOUT_MS, "No client was started");
        if (resolved.errorJson() != null) { throw new IllegalArgumentException("Cannot resolve the client application; check get_applications and its default binding."); }
        var application = resolved.application();
        InfobaseReference infobase = InfobaseAccessSupport.resolveInfobaseReference(application);
        if (infobase == null) { throw new IllegalArgumentException("The application has no infobase; select a file or server infobase application."); }

        var components = PlatformServicesSupport.resolve(IRuntimeComponentManager.class);
        EdtClientRuntime runtime;
        ExecutionContext context = new ExecutionContext();
        context.setProperty("activeLaunch", launch);
        var names = LaunchAttribution.delegateAttributionNames(config, project.project(), manager);
        ExternalInfobaseChangesPolicy updatePolicy = update ? policy : null;
        StandaloneServerPortConflictPolicy launchPortPolicy = portPolicyFor(application.getId(), portPolicy);
        boolean armed = LaunchUpdateDialogAutoConfirmer.arm(update, false, update, updatePolicy,
            names.infobaseName(), launchPortPolicy, names.serverName());
        try
        {
            EdtPreLaunchUpdate.run(update, () -> EdtPreLaunchUpdate.update(project.project(), application,
                launch.getLaunchMode(), context, new NullProgressMonitor()));
            runtime = EdtClientRuntime.resolve(project, application, infobase, components);
            manager.prepare(application, launch.getLaunchMode(), context, new NullProgressMonitor());
        }
        finally
        {
            if (armed)
            {
                LaunchUpdateDialogAutoConfirmer.disarm(update, false, update, updatePolicy,
                    names.infobaseName(), launchPortPolicy, names.serverName());
            }
        }

        Path dump = externalObjectDump(config, overrides);
        RuntimeExecutionArguments arguments = launchArguments(config, infobase, dump, project);
        if (ILaunchManager.DEBUG_MODE.equals(launch.getLaunchMode()))
        {
            Object preparedUrl = context.getProperty("debugUrl").orElse(null);
            EdtClientAttachment.attach(config, launch, application,
                new EdtClientAttachment.AttachRuntime(runtime.installation(), infobase, components), arguments,
                preparedUrl instanceof URL url ? url : null);
        }
        var encoding = PlatformServicesSupport.resolve(IProcessEncodingProvider.class);
        return new EdtClientCommand().build(runtime.client().getFile(), infobase,
            !encoding.isDefault() && encoding.splitInfobaseConnection(), arguments);
    }

    private static RuntimeExecutionArguments launchArguments(ILaunchConfiguration config,
        InfobaseReference infobase, Path dump, ProjectContext project) throws Exception
    {
        var access = config.getAttribute(LaunchConfigUtils.ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS, false)
            ? PlatformServicesSupport.resolve(IInfobaseAccessManager.class).resolveSettings(infobase) : null;
        Version version = project.platformVersion();
        return EdtClientCommand.arguments(config, infobase, access, dump,
            version != null && version.isGreaterThan(Version.V8_3_16));
    }

    private static Path externalObjectDump(ILaunchConfiguration config, LaunchOverrides.Prepared overrides)
        throws Exception
    {
        Path dump = overrides.buildExternalObjectDump();
        if (dump == null)
        {
            String externalProject = config.getAttribute(LaunchConfigUtils.ATTR_EXTERNAL_OBJECT_PROJECT_NAME, (String)null);
            String externalName = config.getAttribute(LaunchConfigUtils.ATTR_EXTERNAL_OBJECT_NAME, (String)null);
            if (externalProject != null && externalName != null)
            {
                var stored = LaunchOverrides.prepareStoredExternalObject(config);
                if (stored.errorJson != null) { throw new IllegalArgumentException("The stored external object cannot be resolved; qualify externalObjectName and retry."); }
                dump = stored.buildExternalObjectDump();
            }
        }
        return dump;
    }

    static StandaloneServerPortConflictPolicy portPolicyFor(String applicationId, StandaloneServerPortConflictPolicy requested)
    {
        return DebugServerTargetSupport.isServerApplicationId(applicationId) ? requested : null;
    }

    /**
     * EDT's own order: the configuration's port, else the application's stored "port" attribute, else a free
     * port. EDT's local target manager refuses -1, so a concrete port is always passed.
     */
    static int localDebugPort(int configured, Supplier<Optional<String>> applicationPort, IntSupplier freePort)
    {
        if (configured > 0)
        {
            return configured;
        }
        Optional<String> stored = applicationPort.get();
        if (stored.isPresent())
        {
            try
            {
                int port = Integer.parseInt(stored.get().trim());
                if (port > 0)
                {
                    return port;
                }
            }
            catch (NumberFormatException ignored)
            {
                // EDT logs and ignores an unparseable stored port too.
            }
        }
        return freePort.getAsInt();
    }

    private static ProjectContext requireProject(String projectName)
    {
        ProjectContext project = ProjectContext.of(projectName);
        if (!project.exists() || !project.isOpen()) { throw new IllegalArgumentException(ProjectContext.notFoundMessage(projectName)); }
        return project;
    }
}
