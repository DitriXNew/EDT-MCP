// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.utils.clientwindow;

import static org.junit.Assert.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.core.runtime.Status;
import org.junit.Test;

public class EdtPreLaunchUpdateTest
{
    @Test public void optOutNeverInvokesTheEdtUpdatePath() throws Exception
    {
        AtomicInteger calls = new AtomicInteger();
        EdtPreLaunchUpdate.run(false, () -> { calls.incrementAndGet(); return Status.OK_STATUS; });
        assertEquals(0, calls.get());
        EdtPreLaunchUpdate.run(true, () -> { calls.incrementAndGet(); return Status.OK_STATUS; });
        assertEquals(1, calls.get());
    }

    @Test public void cancelledFailedOrMissingUpdateResultRefusesClientStart()
    {
        for (var result : new org.eclipse.core.runtime.IStatus[] {Status.CANCEL_STATUS, Status.error("Update failed"), null})
        {
            String message = assertThrows(IllegalStateException.class,
                () -> EdtPreLaunchUpdate.run(true, () -> result)).getMessage();
            assertTrue(message.contains("pre-launch preparation"));
            assertTrue(message.contains("edt_dialog"));
        }
    }

    @Test public void theUpdateIsRefusedWhileABaseProjectChangeHoldsItsProject() throws Exception
    {
        var admission = com.ditrix.edt.mcp.server.utils.PublicationAdmission.shared();
        var project = org.mockito.Mockito.mock(org.eclipse.core.resources.IProject.class);
        org.mockito.Mockito.when(project.getName()).thenReturn("prelaunch-update-refused");
        AtomicInteger calls = new AtomicInteger();
        try (var reservation = admission.reserve(java.util.List.of("prelaunch-update-refused"), "set_extension_base_project for 'Ext'"))
        {
            assertTrue(reservation.acquired());
            String message = assertThrows(IllegalStateException.class, () -> EdtPreLaunchUpdate.admitted(project, null,
                () -> { calls.incrementAndGet(); return Status.OK_STATUS; })).getMessage();
            assertTrue(message, message.contains("base project change is in progress"));
            assertTrue(message, message.contains("set_extension_base_project for 'Ext'"));
            assertTrue(message, message.contains("not updated"));
        }
        assertEquals("EDT's update must not be reached under a base change", 0, calls.get());
        // the change is over: the update runs
        assertSame(Status.OK_STATUS, EdtPreLaunchUpdate.admitted(project, null,
            () -> { calls.incrementAndGet(); return Status.OK_STATUS; }));
        assertEquals(1, calls.get());
    }

    @Test public void theUpdateHoldsItsAdmissionUntilEdtReturnsAlsoWhenItRaises() throws Exception
    {
        var admission = com.ditrix.edt.mcp.server.utils.PublicationAdmission.shared();
        var project = org.mockito.Mockito.mock(org.eclipse.core.resources.IProject.class);
        org.mockito.Mockito.when(project.getName()).thenReturn("prelaunch-update-held");
        var owner = org.mockito.Mockito.mock(org.eclipse.core.resources.IProject.class);
        org.mockito.Mockito.when(owner.getName()).thenReturn("prelaunch-update-held-base");
        var application = org.mockito.Mockito.mock(com.e1c.g5.dt.applications.IApplication.class);
        org.mockito.Mockito.when(application.getProject()).thenReturn(owner);
        boolean[] refusedDuring = new boolean[2];
        EdtPreLaunchUpdate.admitted(project, application, () -> {
            try (var change = admission.reserve(java.util.List.of("prelaunch-update-held"), "probe"))
            {
                refusedDuring[0] = !change.acquired() && change.publishing() != null;
            }
            try (var change = admission.reserve(java.util.List.of("prelaunch-update-held-base"), "probe"))
            {
                refusedDuring[1] = !change.acquired() && change.publishing() != null;
            }
            return Status.OK_STATUS;
        });
        assertTrue("a base change of the launched project is refused while EDT updates", refusedDuring[0]);
        assertTrue("and so is one of the project that owns the application", refusedDuring[1]);

        assertThrows(IllegalStateException.class, () -> EdtPreLaunchUpdate.admitted(project, application,
            () -> { throw new IllegalStateException("update broke"); }));
        try (var change = admission.reserve(java.util.List.of("prelaunch-update-held", "prelaunch-update-held-base"), "probe"))
        {
            assertTrue("released when the update has returned or raised", change.acquired());
        }
    }

    @Test public void unavailableInjectorOwnerNamesTheMissingPlugin()
    {
        String error = assertThrows(IllegalStateException.class, () ->
            com.ditrix.edt.mcp.server.utils.PlatformServicesSupport.resolve("edt.mcp.missing.plugin",
                "MissingPlugin", Object.class)).getMessage();
        assertTrue(error.contains("edt.mcp.missing.plugin"));
        assertTrue(error.contains("enable"));
    }

    @Test public void fileAndClusterInfobasesLeaveStandaloneServerPortDialogsAlone()
    {
        var requested = com.ditrix.edt.mcp.server.utils.StandaloneServerPortConflictPolicy.REASSIGN;
        assertNull(EdtClientPreparation.portPolicyFor("8a45e00b-8904-4264-b998-a08ea5620001", requested));
        assertNull(EdtClientPreparation.portPolicyFor(null, requested));
        assertSame(requested, EdtClientPreparation.portPolicyFor("ServerApplication.fixture", requested));
        assertNull(EdtClientPreparation.portPolicyFor("ServerApplication.fixture", null));
    }
}
