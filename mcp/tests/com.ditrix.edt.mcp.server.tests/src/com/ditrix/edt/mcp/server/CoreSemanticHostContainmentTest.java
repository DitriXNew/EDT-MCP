// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Test;
import org.osgi.framework.FrameworkUtil;

import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant;
import com.ditrix.edt.mcp.server.utils.Junctions;

/** The semantic index enumerates only modules stored inside the project: linked folders and junctions are skipped. */
public class CoreSemanticHostContainmentTest
{
    @Test
    public void enumerationSkipsLinkedFoldersAndJunctions() throws Exception
    {
        Path outside = Files.createTempDirectory("semantic-outside").toRealPath(); //$NON-NLS-1$
        Files.writeString(outside.resolve("Module.bsl"), "// outside\n", StandardCharsets.UTF_8); //$NON-NLS-1$ //$NON-NLS-2$
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject("semantic-contain-" + UUID.randomUUID()); //$NON-NLS-1$
        IDtProjectManager dtManager = mock(IDtProjectManager.class);
        IV8ProjectManager v8Manager = mock(IV8ProjectManager.class);
        IDtProject dt = mock(IDtProject.class);
        IV8Project v8 = mock(IV8Project.class);
        when(dtManager.getDtProject(project)).thenReturn(dt);
        when(v8Manager.getProject(dt)).thenReturn(v8);
        when(v8.getScriptVariant()).thenReturn(ScriptVariant.ENGLISH);
        Path junction = null;
        var context = FrameworkUtil.getBundle(CoreSemanticHost.class).getBundleContext();
        try (var swap = ActivatorSwap.install(a -> {
            when(a.getDtProjectManager()).thenReturn(dtManager);
            when(a.getV8ProjectManager()).thenReturn(v8Manager);
        }); var host = new CoreSemanticHost(context, null))
        {
            project.create(null);
            project.open(null);
            var modules = project.getFolder("src/CommonModules"); //$NON-NLS-1$
            project.getFolder("src").create(true, true, null); //$NON-NLS-1$
            modules.create(true, true, null);
            modules.getFolder("Inside").create(true, true, null); //$NON-NLS-1$
            modules.getFile("Inside/Module.bsl").create(new ByteArrayInputStream(new byte[0]), true, null); //$NON-NLS-1$
            modules.getFolder("Linked").createLink(outside.toUri(), IResource.NONE, null); //$NON-NLS-1$
            junction = modules.getLocation().toFile().toPath().resolve("Junction"); //$NON-NLS-1$
            Junctions.link(junction, outside);
            project.refreshLocal(IResource.DEPTH_INFINITE, new NullProgressMonitor());

            assertEquals(List.of("CommonModules/Inside/Module.bsl"), host.enumerateModules(project.getName()).paths()); //$NON-NLS-1$
        }
        finally
        {
            Junctions.unlink(junction);
            if (project.exists())
            {
                project.refreshLocal(IResource.DEPTH_INFINITE, null);
                project.delete(true, true, null);
            }
            Files.deleteIfExists(outside.resolve("Module.bsl")); //$NON-NLS-1$
            Files.deleteIfExists(outside);
        }
    }
}
