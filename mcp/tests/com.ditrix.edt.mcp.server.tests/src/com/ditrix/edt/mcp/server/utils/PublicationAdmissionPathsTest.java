// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.LaunchOperation;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.AttemptRefusedException;
import com.e1c.g5.dt.applications.ApplicationUpdateState;
import com.e1c.g5.dt.applications.ApplicationUpdateType;
import com.e1c.g5.dt.applications.ExecutionContext;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;

/**
 * Every path that publishes into an infobase takes its {@link PublicationAdmission}: it is refused while a base
 * project change holds its project, and while it runs a base change is refused in turn.
 *
 * <p>Each test uses project names of its own: the admission under test is the process-wide one.
 */
public class PublicationAdmissionPathsTest
{
    private static final String HOLDER = "set_extension_base_project for 'Ext'"; //$NON-NLS-1$
    private static final String APP = "a3f0c9d2-7a55-4f0e-9a51-5b8f0c2d7e11"; //$NON-NLS-1$

    private static PublicationAdmission.Reservation reserve(String... projects)
    {
        PublicationAdmission.Reservation reservation =
            PublicationAdmission.shared().reserve(List.of(projects), HOLDER);
        assertTrue("the test's own reservation must be free", reservation.acquired()); //$NON-NLS-1$
        return reservation;
    }

    /** What a base change would be told right now: the publication in flight, or null when it may reserve. */
    private static String publishingNow(String project)
    {
        try (PublicationAdmission.Reservation probe =
            PublicationAdmission.shared().reserve(List.of(project), "probe")) //$NON-NLS-1$
        {
            return probe.acquired() ? null : probe.publishing();
        }
    }

    private static IProject project(String name)
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(name);
        return project;
    }

    // ------------------------------------------------------------ the platform update

    @Test
    public void thePlatformUpdateIsRefusedWhileABaseChangeHoldsItsProject() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IApplication application = mock(IApplication.class);
        try (PublicationAdmission.Reservation reservation = reserve("paths-update-refused")) //$NON-NLS-1$
        {
            StandaloneServerStateRecovery.updateWithRecovery(manager, project("paths-update-refused"), //$NON-NLS-1$
                application, APP, ApplicationUpdateType.INCREMENTAL, new ExecutionContext(),
                new NullProgressMonitor());
            fail("an update under a base change must be refused"); //$NON-NLS-1$
        }
        catch (AttemptRefusedException e)
        {
            assertTrue(e.getMessage(), e.getMessage().contains("base project change is in progress")); //$NON-NLS-1$
            assertTrue(e.getMessage(), e.getMessage().contains(HOLDER));
            assertTrue(e.getMessage(), e.getMessage().contains("Nothing was updated")); //$NON-NLS-1$
        }
        // No server state read, stop, restart or update for a refused target.
        verifyZeroInteractions(manager);
        assertNull("a refused update holds nothing", publishingNow("paths-update-refused")); //$NON-NLS-1$
    }

    @Test
    public void thePlatformUpdateIsRefusedByTheProjectThatOwnsTheApplication() throws Exception
    {
        // asked for an extension, the application belongs to its base: the base change of ANOTHER extension of
        // that base holds the base
        IApplicationManager manager = mock(IApplicationManager.class);
        IApplication application = mock(IApplication.class);
        IProject owner = project("paths-owner-base"); //$NON-NLS-1$
        when(application.getProject()).thenReturn(owner);
        try (PublicationAdmission.Reservation reservation = reserve("paths-owner-ext", "paths-owner-base")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            StandaloneServerStateRecovery.updateWithRecovery(manager, project("paths-owner-other-ext"), //$NON-NLS-1$
                application, APP, ApplicationUpdateType.INCREMENTAL, new ExecutionContext(),
                new NullProgressMonitor());
            fail("an update of the reserved base's application must be refused"); //$NON-NLS-1$
        }
        catch (AttemptRefusedException e)
        {
            assertTrue(e.getMessage(), e.getMessage().contains("base project change is in progress")); //$NON-NLS-1$
        }
        verify(manager, never()).update(any(), any(), any(), any());
    }

    @Test
    public void thePlatformUpdateHoldsItsAdmissionUntilItReturns() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IApplication application = mock(IApplication.class);
        IProject owner = project("paths-update-held-base"); //$NON-NLS-1$
        when(application.getProject()).thenReturn(owner);
        String[] during = new String[2];
        when(manager.update(any(), any(), any(), any())).thenAnswer(invocation -> {
            during[0] = publishingNow("paths-update-held"); //$NON-NLS-1$
            during[1] = publishingNow("paths-update-held-base"); //$NON-NLS-1$
            return ApplicationUpdateState.UPDATED;
        });

        ApplicationUpdateState state = StandaloneServerStateRecovery.updateWithRecovery(manager,
            project("paths-update-held"), application, APP, ApplicationUpdateType.INCREMENTAL, //$NON-NLS-1$
            new ExecutionContext(), new NullProgressMonitor());

        assertEquals(ApplicationUpdateState.UPDATED, state);
        assertTrue("a base change of the asked project is refused while the update runs: " + during[0], //$NON-NLS-1$
            during[0] != null && during[0].contains(APP));
        assertTrue("and so is one of the project that owns the application: " + during[1], //$NON-NLS-1$
            during[1] != null && during[1].contains(APP));
        assertNull("released when the update has returned", publishingNow("paths-update-held")); //$NON-NLS-1$
        assertNull(publishingNow("paths-update-held-base")); //$NON-NLS-1$
    }

    @Test
    public void aFailedPlatformUpdateReleasesItsAdmission() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        when(manager.update(any(), any(), any(), any())).thenThrow(new IllegalStateException("disk full")); //$NON-NLS-1$
        try
        {
            StandaloneServerStateRecovery.updateWithRecovery(manager, project("paths-update-failed"), //$NON-NLS-1$
                mock(IApplication.class), APP, ApplicationUpdateType.INCREMENTAL, new ExecutionContext(),
                new NullProgressMonitor());
            fail("the update failure must propagate"); //$NON-NLS-1$
        }
        catch (RuntimeException e)
        {
            assertFalse(e instanceof AttemptRefusedException);
        }
        assertNull(publishingNow("paths-update-failed")); //$NON-NLS-1$
    }

    // ------------------------------------------------------------ the launch delegate

    private static ILaunchConfiguration launchConfig(String name, String projectName) throws Exception
    {
        ILaunchConfiguration config = mock(ILaunchConfiguration.class);
        when(config.getName()).thenReturn(name);
        when(config.getAttribute(LaunchConfigUtils.ATTR_PROJECT_NAME, "")).thenReturn(projectName); //$NON-NLS-1$
        when(config.getAttribute(LaunchConfigUtils.ATTR_APPLICATION_ID, "")).thenReturn(APP); //$NON-NLS-1$
        return config;
    }

    @Test
    public void theLaunchDelegateIsNotCalledWhileABaseChangeHoldsTheProject() throws Exception
    {
        ILaunchConfiguration config = launchConfig("Refused launch", "paths-launch-refused"); //$NON-NLS-1$ //$NON-NLS-2$
        try (PublicationAdmission.Reservation reservation = reserve("paths-launch-refused")) //$NON-NLS-1$
        {
            StandaloneServerStateRecovery.launchWithRecovery(config, ILaunchManager.RUN_MODE,
                new NullProgressMonitor());
            fail("a launch under a base change must be refused"); //$NON-NLS-1$
        }
        catch (CoreException e)
        {
            assertTrue(e.getMessage(), e.getMessage().contains("base project change is in progress")); //$NON-NLS-1$
            assertTrue(e.getMessage(), e.getMessage().contains(HOLDER));
            assertTrue(e.getMessage(), e.getMessage().contains("Nothing was launched")); //$NON-NLS-1$
            assertFalse("a refusal is not an abandoned launch", //$NON-NLS-1$
                StandaloneServerStateRecovery.isAbandonedLaunch(e));
        }
        verify(config, never()).launch(any(), any());
        assertNull(publishingNow("paths-launch-refused")); //$NON-NLS-1$
    }

    @Test
    public void theLaunchDelegateRunsUnderAnAdmissionHeldUntilItReturns() throws Exception
    {
        ILaunchConfiguration config = launchConfig("Held launch", "paths-launch-held"); //$NON-NLS-1$ //$NON-NLS-2$
        String[] during = new String[1];
        ILaunch launch = mock(ILaunch.class);
        doAnswer(invocation -> {
            // EDT's delegate updates the infobase in here
            during[0] = publishingNow("paths-launch-held"); //$NON-NLS-1$
            return launch;
        }).when(config).launch(any(), any(IProgressMonitor.class));

        assertEquals(launch, StandaloneServerStateRecovery.launchWithRecovery(config, ILaunchManager.RUN_MODE,
            new NullProgressMonitor()));

        assertTrue("a base change is refused while the delegate runs: " + during[0], //$NON-NLS-1$
            during[0] != null && during[0].contains("Held launch")); //$NON-NLS-1$
        assertNull("released when the delegate has returned", publishingNow("paths-launch-held")); //$NON-NLS-1$
    }

    @Test
    public void aFailedLaunchReleasesItsAdmission() throws Exception
    {
        ILaunchConfiguration config = launchConfig("Failing launch", "paths-launch-failed"); //$NON-NLS-1$ //$NON-NLS-2$
        doAnswer(invocation -> {
            throw new IllegalStateException("delegate broke"); //$NON-NLS-1$
        }).when(config).launch(any(), any(IProgressMonitor.class));
        try
        {
            StandaloneServerStateRecovery.launchWithRecovery(config, ILaunchManager.RUN_MODE,
                new NullProgressMonitor());
            fail("the delegate failure must propagate"); //$NON-NLS-1$
        }
        catch (CoreException | RuntimeException e)
        {
            assertFalse(String.valueOf(e.getMessage()).contains("base project change")); //$NON-NLS-1$
        }
        assertNull(publishingNow("paths-launch-failed")); //$NON-NLS-1$
    }

    // ------------------------------------------------------------ the launch operation

    @Test
    public void aLaunchOperationIsRefusedWhileABaseChangeHoldsTheProjectAndKeepsNoLock()
    {
        String project = "paths-operation-refused"; //$NON-NLS-1$
        try (PublicationAdmission.Reservation reservation = reserve(project))
        {
            try (LaunchOperation operation = LaunchLifecycleUtils.tryLaunchOperation(project, APP))
            {
                assertTrue(operation.error(), operation.error().contains("base project change is in progress")); //$NON-NLS-1$
                assertTrue(operation.error(), operation.error().contains(HOLDER));
                assertTrue(operation.error(), operation.error().contains("Nothing was launched")); //$NON-NLS-1$
                assertFalse("a refused operation must not keep the infobase lock", //$NON-NLS-1$
                    LaunchLifecycleUtils.lockFor(project, APP).isHeldByCurrentThread());
            }
        }
        // the change is over: the launch is admitted
        try (LaunchOperation operation = LaunchLifecycleUtils.tryLaunchOperation(project, APP))
        {
            assertNull(operation.error());
        }
        assertFalse(LaunchLifecycleUtils.lockFor(project, APP).isHeldByCurrentThread());
    }

    @Test
    public void aLaunchOperationHoldsItsAdmissionUntilItIsClosedNestedOnesIncluded()
    {
        String project = "paths-operation-held"; //$NON-NLS-1$
        LaunchOperation outer = LaunchLifecycleUtils.tryLaunchOperation(project, APP);
        assertNull(outer.error());
        String label = publishingNow(project);
        assertTrue(label, label != null && label.contains(APP) && label.contains(project));

        // the dispatch nested in its caller's operation, on the same thread
        LaunchOperation inner = LaunchLifecycleUtils.tryLaunchOperation(project, APP);
        assertNull(inner.error());
        inner.close();
        assertTrue("the outer operation still publishes", publishingNow(project) != null); //$NON-NLS-1$
        outer.close();
        assertNull("released with the last operation", publishingNow(project)); //$NON-NLS-1$
        assertFalse(LaunchLifecycleUtils.lockFor(project, APP).isHeldByCurrentThread());
    }

    // ------------------------------------------------------------ the scope

    @Test
    public void theScopeOfAPublicationNeverThrowsAndAlwaysNamesTheAskedProject()
    {
        assertEquals(Set.of(), PublicationScope.of((IProject)null));
        assertEquals(Set.of(), PublicationScope.ofName(null));
        assertEquals(Set.of(), PublicationScope.ofName(" ")); //$NON-NLS-1$
        assertTrue(PublicationScope.ofName("paths-scope-absent").contains("paths-scope-absent")); //$NON-NLS-1$ //$NON-NLS-2$
        // a name the workspace cannot even hold a project for
        assertTrue(PublicationScope.ofName("a/b").contains("a/b")); //$NON-NLS-1$ //$NON-NLS-2$

        IProject asked = project("paths-scope-ext"); //$NON-NLS-1$
        IApplication application = mock(IApplication.class);
        IProject owner = project("paths-scope-base"); //$NON-NLS-1$
        when(application.getProject()).thenReturn(owner);
        assertEquals(Set.of("paths-scope-ext", "paths-scope-base"), PublicationScope.of(asked, application)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Set.of("paths-scope-ext"), PublicationScope.of(asked, null)); //$NON-NLS-1$

        IApplication broken = mock(IApplication.class);
        when(broken.getProject()).thenThrow(new IllegalStateException("disposed")); //$NON-NLS-1$
        assertEquals(Set.of("paths-scope-ext"), PublicationScope.of(asked, broken)); //$NON-NLS-1$
    }
}
