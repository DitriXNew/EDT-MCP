/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import java.util.function.UnaryOperator;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.debug.core.ILaunchConfiguration;

import com.ditrix.edt.mcp.server.host.PluginContext;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.BranchInfobaseBinding;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.BranchBindingLock;
import com.google.gson.JsonParser;

/** Saved attach validation at the launch dispatch boundary. */
final class SavedAttachBinding
{
    private SavedAttachBinding() { }

    @FunctionalInterface
    interface AttachBindingCheck
    {
        String validate(String projectName, String applicationId, String alias);
    }

    static String savedAttachBindingError(ILaunchConfiguration config, String typeId, String projectName,
        AttachBindingCheck bindingCheck) throws CoreException
    {
        if (!isManagedRemoteAttach(config, typeId))
        {
            return null;
        }
        String applicationId = config.getAttribute(LaunchConfigUtils.ATTR_APPLICATION_ID, (String) null);
        if (applicationId == null || applicationId.isBlank())
        {
            return ToolResult.error("The MCP Attach configuration has no saved application. Recreate it for the current branch.").toJson(); //$NON-NLS-1$
        }
        if (projectName.isBlank())
        {
            return ToolResult.error("The bound Attach configuration has no EDT project. Recreate it for the current branch.").toJson();
        }
        String alias = config.getAttribute(LaunchConfigUtils.ATTR_DEBUG_INFOBASE_ALIAS, (String) null);
        return bindingCheck.validate(projectName, applicationId, alias);
    }

    static String validateSavedAttachBinding(String projectName, String applicationId, String alias)
    {
        IProject project = ProjectContext.of(projectName).project();
        return project == null ? ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson()
            : CreateLaunchConfigTool.validateAttachBinding(project, applicationId, alias);
    }

    private static boolean isManagedRemoteAttach(ILaunchConfiguration config, String typeId) throws CoreException
    {
        return LaunchConfigUtils.TYPE_REMOTE_RUNTIME.equals(typeId)
            && config.getAttribute(LaunchConfigUtils.ATTR_MCP_MANAGED_ATTACH, false);
    }

    static final class AttachRefusal extends CoreException
    {
        private static final long serialVersionUID = 1L;

        AttachRefusal(String message)
        {
            super(new Status(IStatus.INFO, PluginContext.PLUGIN_ID, message));
        }
    }

    @FunctionalInterface
    interface LaunchDispatch
    {
        void run() throws CoreException;
    }

    // Validate at the dispatch boundary only: an earlier association lookup can see the previous
    // branch while EDT imports the checked-out model.
    static void dispatchWithAttachBinding(ILaunchConfiguration config, UnaryOperator<String> checkoutReloadCheck,
        AttachBindingCheck bindingCheck, LaunchDispatch dispatch) throws CoreException
    {
        String typeId = LaunchConfigUtils.getConfigTypeId(config);
        if (!isManagedRemoteAttach(config, typeId))
        {
            dispatch.run();
            return;
        }

        if (!BranchBindingLock.tryLock())
        {
            throw new AttachRefusal("Refusing Attach: " + BranchBindingLock.busyReason()); //$NON-NLS-1$
        }

        try
        {
            String projectName = config.getAttribute(LaunchConfigUtils.ATTR_PROJECT_NAME, ""); //$NON-NLS-1$
            String branchTransition = BranchInfobaseBinding.attachBranchTransitionError(projectName, checkoutReloadCheck);
            if (branchTransition != null)
            {
                throw new AttachRefusal(branchTransition);
            }
            String refusal = savedAttachBindingError(config, typeId, projectName, bindingCheck);
            if (refusal != null)
            {
                String message = JsonParser.parseString(refusal).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
                throw new AttachRefusal(message);
            }
            dispatch.run();
        }
        finally
        {
            BranchBindingLock.unlock();
        }
    }
}
