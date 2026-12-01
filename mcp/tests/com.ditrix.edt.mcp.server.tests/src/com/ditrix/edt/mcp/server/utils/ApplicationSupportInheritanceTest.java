/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.ApplicationSupport.ApplicationOwner;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport.InheritedApplications;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBaseProject;
import com.e1c.g5.dt.applications.ApplicationException;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The shared "which project's applications does this project resolve to" rule behind
 * {@code get_applications}, {@code infobase_sessions}, {@code update_database} and
 * {@code get_event_log} (issue #1056). The dependent-project queries are scripted through
 * {@link FakeDependentProjects}; the application manager is a mock, so these tests prove the routing
 * and the refusal texts, not the behaviour of a real {@code IApplicationManager}.
 */
public class ApplicationSupportInheritanceTest
{
    private static final long GENEROUS_MS = 60_000L;
    private static final String NOTHING_DONE = "Nothing was done"; //$NON-NLS-1$

    private static IProject project(String name, boolean open)
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(name);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(open);
        return project;
    }

    private static String error(ApplicationOwner owner)
    {
        assertNotNull("a refusal was expected", owner.errorJson()); //$NON-NLS-1$
        JsonObject json = JsonParser.parseString(owner.errorJson()).getAsJsonObject();
        assertFalse(json.get("success").getAsBoolean()); //$NON-NLS-1$
        return json.get("error").getAsString(); //$NON-NLS-1$
    }

    @Test
    public void aConfigurationProjectOwnsItsApplicationsWithoutAnyRead() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = project("Trade", true); //$NON-NLS-1$

        ApplicationOwner owner = ApplicationSupport.resolveApplicationOwner(manager, trade, GENEROUS_MS,
            NOTHING_DONE, new FakeDependentProjects());

        assertTrue(owner.ok());
        assertSame(trade, owner.project());
        assertNull(owner.inheritedFromProject());
        verifyZeroInteractions(manager);
    }

    @Test
    public void anExtensionWithoutApplicationsResolvesToTheOpenBaseProject() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = project("Trade", true); //$NON-NLS-1$
        IProject extension = project("Trade.Helper", true); //$NON-NLS-1$
        IApplication application = mock(IApplication.class);
        when(manager.getApplications(extension)).thenReturn(Collections.emptyList());
        when(manager.getApplications(trade)).thenReturn(List.of(application));

        ApplicationOwner owner = ApplicationSupport.resolveApplicationOwner(manager, extension, GENEROUS_MS,
            NOTHING_DONE, new FakeDependentProjects().dependent(extension, trade));

        assertTrue(owner.ok());
        assertSame("applications must be addressed through the BASE project", trade, owner.project()); //$NON-NLS-1$
        assertEquals("Trade", owner.inheritedFromProject()); //$NON-NLS-1$
    }

    @Test
    public void aDependentProjectWithItsOwnApplicationsDoesNotInherit() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = project("Trade", true); //$NON-NLS-1$
        IProject extension = project("Trade.Helper", true); //$NON-NLS-1$
        IApplication own = mock(IApplication.class);
        when(manager.getApplications(extension)).thenReturn(List.of(own));

        ApplicationOwner owner = ApplicationSupport.resolveApplicationOwner(manager, extension, GENEROUS_MS,
            NOTHING_DONE, new FakeDependentProjects().dependent(extension, trade));

        assertTrue(owner.ok());
        assertSame(extension, owner.project());
        assertNull(owner.inheritedFromProject());
        verify(manager, never()).getApplications(trade);
    }

    @Test
    public void listingInheritsExactlyWhatGetApplicationsReports() throws Exception
    {
        // get_applications delegates to this very method: own list first, base list only when
        // the own list is empty, the base project only when it exists and is open.
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = project("Trade", true); //$NON-NLS-1$
        IProject extension = project("Trade.Helper", true); //$NON-NLS-1$
        IApplication application = mock(IApplication.class);
        when(manager.getApplications(extension)).thenReturn(Collections.emptyList());
        when(manager.getApplications(trade)).thenReturn(List.of(application));

        InheritedApplications found = ApplicationSupport.listApplicationsInheriting(manager, extension,
            GENEROUS_MS, new FakeDependentProjects().dependent(extension, trade));

        assertTrue(found.concluded());
        assertEquals(List.of(application), found.applications());
        assertSame(trade, found.applicationsProject());
        assertEquals("Trade", found.inheritedFromProject()); //$NON-NLS-1$
    }

    @Test
    public void listingKeepsTheNamedProjectsEmptyAnswerWhenTheBaseHasNothingEither() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = project("Trade", true); //$NON-NLS-1$
        IProject extension = project("Trade.Helper", true); //$NON-NLS-1$
        when(manager.getApplications(any(IProject.class))).thenReturn(Collections.emptyList());

        InheritedApplications found = ApplicationSupport.listApplicationsInheriting(manager, extension,
            GENEROUS_MS, new FakeDependentProjects().dependent(extension, trade));

        assertTrue(found.concluded());
        assertTrue(found.applications().isEmpty());
        assertSame(extension, found.applicationsProject());
        assertNull(found.inheritedFromProject());
    }

    @Test
    public void aClosedBaseIsNotListedAndIsNamedInTheRefusal() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = project("Trade", false); //$NON-NLS-1$
        IProject extension = project("Trade.Helper", true); //$NON-NLS-1$
        when(manager.getApplications(extension)).thenReturn(Collections.emptyList());

        ApplicationOwner owner = ApplicationSupport.resolveApplicationOwner(manager, extension, GENEROUS_MS,
            NOTHING_DONE, new FakeDependentProjects().dependent(extension, trade));

        String error = error(owner);
        assertTrue(error, error.contains("Base project 'Trade' of 'Trade.Helper' is closed")); //$NON-NLS-1$
        assertTrue("the refusal must say what was not done: " + error, error.endsWith(NOTHING_DONE + ".")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(error, error.contains("no default application")); //$NON-NLS-1$
        verify(manager, never()).getApplications(trade);
    }

    @Test
    public void aBaseWithoutApplicationsIsRefusedNamingBothProjectsAndTheRoute() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = project("Trade", true); //$NON-NLS-1$
        IProject extension = project("Trade.Helper", true); //$NON-NLS-1$
        when(manager.getApplications(any(IProject.class))).thenReturn(Collections.emptyList());

        String error = error(ApplicationSupport.resolveApplicationOwner(manager, extension, GENEROUS_MS,
            NOTHING_DONE, new FakeDependentProjects().dependent(extension, trade)));

        assertTrue(error, error.contains("Neither project 'Trade.Helper' nor its base project 'Trade' has applications")); //$NON-NLS-1$
        assertTrue(error, error.contains("get_applications")); //$NON-NLS-1$
        assertTrue(error, error.contains("create_infobase")); //$NON-NLS-1$
    }

    @Test
    public void anUnlinkedExtensionIsToldItHasNoBaseProject() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject extension = project("Orphan.Ext", true); //$NON-NLS-1$
        when(manager.getApplications(extension)).thenReturn(Collections.emptyList());

        String error = error(ApplicationSupport.resolveApplicationOwner(manager, extension, GENEROUS_MS,
            NOTHING_DONE, new FakeDependentProjects().dependent(extension, null)
                .manifest(extension, DeclaredBaseProject.NONE, null)));

        assertTrue(error, error.contains("not linked to any base configuration project")); //$NON-NLS-1$
        assertFalse(error, error.contains("no default application")); //$NON-NLS-1$
    }

    @Test
    public void aDeclaredButUnresolvedBaseIsRetryableNotUnlinked() throws Exception
    {
        // The runtime parent is null while the base is closed or still opening (EDT restart):
        // that must not be reported as "not linked".
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject extension = project("Trade.Helper", true); //$NON-NLS-1$
        when(manager.getApplications(extension)).thenReturn(Collections.emptyList());

        String error = error(ApplicationSupport.resolveApplicationOwner(manager, extension, GENEROUS_MS,
            NOTHING_DONE, new FakeDependentProjects().dependent(extension, null)
                .manifest(extension, DeclaredBaseProject.DECLARED, "Trade"))); //$NON-NLS-1$

        assertTrue(error, error.contains("linked to base project 'Trade' but EDT has not resolved it")); //$NON-NLS-1$
        assertFalse(error, error.contains("not linked to any")); //$NON-NLS-1$
    }

    @Test
    public void anUnreadableManifestIsNeitherLinkedNorUnlinked() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject extension = project("Trade.Helper", true); //$NON-NLS-1$
        when(manager.getApplications(extension)).thenReturn(Collections.emptyList());

        String error = error(ApplicationSupport.resolveApplicationOwner(manager, extension, GENEROUS_MS,
            NOTHING_DONE, new FakeDependentProjects().dependent(extension, null)));

        assertTrue(error, error.contains("could not be determined")); //$NON-NLS-1$
        assertFalse(error, error.contains("not linked to any")); //$NON-NLS-1$
    }

    @Test
    public void aFailedListingIsReportedNotReadAsNoApplications() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject extension = project("Trade.Helper", true); //$NON-NLS-1$
        when(manager.getApplications(extension)).thenThrow(new ApplicationException("provider down")); //$NON-NLS-1$

        String error = error(ApplicationSupport.resolveApplicationOwner(manager, extension, GENEROUS_MS,
            NOTHING_DONE, new FakeDependentProjects().dependent(extension, null)));

        assertTrue(error, error.contains("provider down")); //$NON-NLS-1$
        assertTrue(error, error.contains("Retry once EDT is responsive")); //$NON-NLS-1$
        assertFalse(error, error.contains("not linked")); //$NON-NLS-1$
    }

    @Test
    public void aWedgedBaseListingIsADeadlineNotAnAbsence() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = project("Trade", true); //$NON-NLS-1$
        IProject extension = project("Trade.Helper", true); //$NON-NLS-1$
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        when(manager.getApplications(extension)).thenReturn(Collections.emptyList());
        when(manager.getApplications(trade)).thenAnswer(invocation -> {
            try
            {
                release.await(30, TimeUnit.SECONDS);
                return Collections.emptyList();
            }
            finally
            {
                finished.countDown();
            }
        });
        try
        {
            String error = error(ApplicationSupport.resolveApplicationOwner(manager, extension, 250L,
                NOTHING_DONE, new FakeDependentProjects().dependent(extension, trade)));

            assertTrue(error, error.contains("the EDT application list for project 'Trade'")); //$NON-NLS-1$
            assertTrue(error, error.contains("says nothing about whether project 'Trade.Helper'")); //$NON-NLS-1$
            assertFalse(error, error.contains("Neither project")); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
            assertTrue(finished.await(5, TimeUnit.SECONDS));
        }
    }

    // ---- markInherited ----

    @Test
    public void markInheritedEchoesTheRequestedProjectAndNamesTheBase()
    {
        String preview = "{\"success\":true,\"project\":\"Trade\",\"message\":\"PREVIEW: x\",\"action\":\"preview\"}"; //$NON-NLS-1$

        JsonObject json = JsonParser.parseString(ApplicationSupport.markInherited(preview, "Trade.Helper", //$NON-NLS-1$
            "Trade", "NOTE: base.")).getAsJsonObject(); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("Trade.Helper", json.get("project").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Trade", json.get("inheritedFromProject").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("PREVIEW: x NOTE: base.", json.get("message").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("preview", json.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void markInheritedKeepsTheExplicitNullsOfTheOriginalResult()
    {
        String preview = "{\"success\":true,\"project\":\"Trade\",\"hint\":null}"; //$NON-NLS-1$

        JsonObject json = JsonParser.parseString(ApplicationSupport.markInherited(preview, "Trade.Helper", //$NON-NLS-1$
            "Trade", null)).getAsJsonObject(); //$NON-NLS-1$

        assertTrue("a redirected result must keep the shape the tool produced", json.has("hint")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(json.get("hint").isJsonNull()); //$NON-NLS-1$
    }

    @Test
    public void markInheritedIsIdempotent()
    {
        String once = ApplicationSupport.markInherited(
            "{\"success\":true,\"project\":\"Trade\",\"message\":\"Done\"}", "Trade.Helper", "Trade", "NOTE."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

        assertEquals(once, ApplicationSupport.markInherited(once, "Trade.Helper", "Trade", "NOTE.")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void markInheritedLeavesAnErrorMessageAloneAndAddsNoProjectKey()
    {
        String refusal = "{\"success\":false,\"error\":\"boom\"}"; //$NON-NLS-1$

        JsonObject json = JsonParser.parseString(ApplicationSupport.markInherited(refusal, "Trade.Helper", //$NON-NLS-1$
            "Trade", "NOTE.")).getAsJsonObject(); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("boom", json.get("error").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Trade", json.get("inheritedFromProject").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(json.has("project")); //$NON-NLS-1$
    }

    @Test
    public void markInheritedPassesThroughWithoutABaseOrWithAPayloadThatIsNoObject()
    {
        String json = "{\"success\":true,\"project\":\"Trade\"}"; //$NON-NLS-1$
        assertSame(json, ApplicationSupport.markInherited(json, "Trade", null, "NOTE.")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("not json", ApplicationSupport.markInherited("not json", "Trade.Helper", "Trade", null)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    // ==================== #1056 audit: the one shared re-check of a routed target ====================

    /** A check that throws proves nothing: the target is refused, never passed. */
    @Test
    public void testATargetCheckThatThrowsIsARefusalNotAPass()
    {
        IProject trade = project("Trade", true); //$NON-NLS-1$
        int[] calls = {0};
        ApplicationSupport.DependentProjects flaky = new ApplicationSupport.DependentProjects()
        {
            @Override
            public boolean isDependent(IProject p)
            {
                calls[0]++;
                if (calls[0] > 1)
                {
                    throw new IllegalStateException("model disposed"); //$NON-NLS-1$
                }
                return false;
            }

            @Override
            public boolean isExternalObjects(IProject p)
            {
                return false;
            }

            @Override
            public IProject baseOf(IProject p)
            {
                return null;
            }

            @Override
            public DeclaredBaseProject declaredBase(IProject p)
            {
                return DeclaredBaseProject.NONE;
            }

            @Override
            public String declaredBaseName(IProject p)
            {
                return null;
            }
        };
        ApplicationSupport.PinnedTarget target = ApplicationSupport.PinnedTarget.capture("Trade", trade, flaky, true); //$NON-NLS-1$

        String refusal = target.recheck(name -> null);

        assertNotNull(refusal);
        assertTrue(refusal, refusal.contains("could not be checked again")); //$NON-NLS-1$
    }

    /** A dependent target whose owner was never recorded cannot be confirmed: fail closed. */
    @Test
    public void testADependentTargetWithoutAnOwnerIsRefused()
    {
        IProject trade = project("Trade", true); //$NON-NLS-1$
        IProject extension = project("Trade.Helper", true); //$NON-NLS-1$
        ApplicationSupport.PinnedTarget target = ApplicationSupport.PinnedTarget.capture("Trade.Helper", //$NON-NLS-1$
            extension, new FakeDependentProjects().dependent(extension, trade), false);

        String refusal = target.recheck(null);

        assertNotNull(refusal);
        assertTrue(refusal, refusal.contains("could not be resolved again")); //$NON-NLS-1$
    }

    /** #1074 review (1): the re-check without a read confirms the rest and never calls the owner reader. */
    @Test
    public void testARecheckWithoutAReadDoesNotReadTheOwnerAgain()
    {
        IProject trade = project("Trade", true); //$NON-NLS-1$
        IProject extension = project("Trade.Helper", true); //$NON-NLS-1$
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        ApplicationSupport.PinnedTarget target = ApplicationSupport.PinnedTarget.capture("Trade.Helper", //$NON-NLS-1$
            extension, dependents, false);
        int[] reads = {0};
        ApplicationOwner owner = new ApplicationOwner(trade, "Trade", null, List.of()); //$NON-NLS-1$
        target.owner(owner, () -> {
            reads[0]++;
            return owner;
        });

        assertNull(target.recheck(null));
        assertEquals(1, reads[0]);
        assertNull(target.recheckWithoutRead(null));
        assertNull(target.recheckWithoutRead(null));
        assertEquals("only recheck() reads the owner", 1, reads[0]); //$NON-NLS-1$

        when(extension.isOpen()).thenReturn(false);
        String refusal = target.recheckWithoutRead(null);
        assertNotNull(refusal);
        assertTrue(refusal, refusal.contains("is no longer open")); //$NON-NLS-1$
        assertEquals(1, reads[0]);
    }

    /** #1074 review (1): with no owner ever read there is nothing to stand for it - refused, not passed. */
    @Test
    public void testARecheckWithoutAReadFailsClosedWhenNoOwnerWasRead()
    {
        IProject trade = project("Trade", true); //$NON-NLS-1$
        IProject extension = project("Trade.Helper", true); //$NON-NLS-1$
        ApplicationSupport.PinnedTarget target = ApplicationSupport.PinnedTarget.capture("Trade.Helper", //$NON-NLS-1$
            extension, new FakeDependentProjects().dependent(extension, trade), false);
        target.owner(null, () -> new ApplicationOwner(trade, "Trade", null, List.of())); //$NON-NLS-1$

        String refusal = target.recheckWithoutRead(null);

        assertNotNull(refusal);
        assertTrue(refusal, refusal.contains("could not be resolved again")); //$NON-NLS-1$
    }

    /** #1074 review (1): a failed read is remembered as no owner - the read-free re-check after it refuses too. */
    @Test
    public void testARecheckWithoutAReadAfterAFailedReadIsRefused()
    {
        IProject trade = project("Trade", true); //$NON-NLS-1$
        IProject extension = project("Trade.Helper", true); //$NON-NLS-1$
        ApplicationSupport.PinnedTarget target = ApplicationSupport.PinnedTarget.capture("Trade.Helper", //$NON-NLS-1$
            extension, new FakeDependentProjects().dependent(extension, trade), false);
        boolean[] fail = {false};
        target.owner(new ApplicationOwner(trade, "Trade", null, List.of()), () -> { //$NON-NLS-1$
            if (fail[0])
            {
                throw new IllegalStateException("model unavailable"); //$NON-NLS-1$
            }
            return new ApplicationOwner(trade, "Trade", null, List.of()); //$NON-NLS-1$
        });
        assertNull(target.recheck(null));
        fail[0] = true;
        assertNotNull(target.recheck(null));

        String refusal = target.recheckWithoutRead(null);

        assertNotNull(refusal);
        assertTrue(refusal, refusal.contains("could not be resolved again")); //$NON-NLS-1$
    }

    /** #1074 review (3): applications read from a base for a project that was not dependent when pinned. */
    @Test
    public void testAnInheritedOwnerOfAProjectPinnedAsNotDependentIsRefused()
    {
        IProject trade = project("Trade", true); //$NON-NLS-1$
        IProject extension = project("Trade.Helper", true); //$NON-NLS-1$
        ApplicationSupport.PinnedTarget target = ApplicationSupport.PinnedTarget.capture("Trade.Helper", //$NON-NLS-1$
            extension, new FakeDependentProjects(), false);
        ApplicationOwner owner = new ApplicationOwner(trade, "Trade", null, List.of()); //$NON-NLS-1$
        target.owner(owner, () -> owner);

        String refusal = target.recheck(null);

        assertNotNull(refusal);
        assertTrue(refusal, refusal.startsWith("The kind of project 'Trade.Helper'")); //$NON-NLS-1$
    }

    // ==================== #1056 round 8: what is pinned before the first wait, and how it is confirmed ====================

    /** Codex round 8 on #1074 (4747447630): the base pinned BEFORE the first listing decides, not the listed one. */
    @Test
    public void testAnOwnerInheritedFromAnotherBaseThanThePinnedOneIsRefused()
    {
        IProject trade = project("Trade", true); //$NON-NLS-1$
        IProject other = project("Other", true); //$NON-NLS-1$
        IProject extension = project("Trade.Helper", true); //$NON-NLS-1$
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        ApplicationSupport.PinnedTarget target = ApplicationSupport.PinnedTarget.capture("Trade.Helper", //$NON-NLS-1$
            extension, dependents, false);
        // Relinked while the extension's own applications were listed: the base listing read 'Other'.
        dependents.dependent(extension, other);
        ApplicationOwner listed = new ApplicationOwner(other, "Other", null, List.of()); //$NON-NLS-1$
        target.owner(listed, () -> listed);

        String afterTheFirstRead = target.recheckWithoutRead(null);
        String afterAWait = target.recheck(null);

        assertNotNull("everything is consistently 'Other' now, but 'Trade' was pinned", afterTheFirstRead); //$NON-NLS-1$
        assertTrue(afterTheFirstRead, afterTheFirstRead.contains("was 'Trade' when the call was routed")); //$NON-NLS-1$
        assertTrue(afterTheFirstRead, afterTheFirstRead.contains("read from 'Other'")); //$NON-NLS-1$
        assertEquals(afterTheFirstRead, afterAWait);
    }

    /** Codex round 8 on #1074 (4747447630): a base that resolved only during the first listing was not pinned either. */
    @Test
    public void testAnOwnerInheritedFromABaseThatWasNotResolvedWhenPinnedIsRefused()
    {
        IProject trade = project("Trade", true); //$NON-NLS-1$
        IProject extension = project("Trade.Helper", true); //$NON-NLS-1$
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, null);
        ApplicationSupport.PinnedTarget target = ApplicationSupport.PinnedTarget.capture("Trade.Helper", //$NON-NLS-1$
            extension, dependents, false);
        dependents.dependent(extension, trade);
        ApplicationOwner listed = new ApplicationOwner(trade, "Trade", null, List.of()); //$NON-NLS-1$
        target.owner(listed, () -> listed);

        String refusal = target.recheckWithoutRead(null);

        assertNotNull(refusal);
        assertTrue(refusal, refusal.contains("was not resolved when the call was routed")); //$NON-NLS-1$
    }

    /** The first owner read stands for the read-free re-check that follows it: no second read, no refusal. */
    @Test
    public void testTheFirstOwnerReadIsConfirmedWithoutReadingAgain()
    {
        IProject trade = project("Trade", true); //$NON-NLS-1$
        IProject extension = project("Trade.Helper", true); //$NON-NLS-1$
        ApplicationSupport.PinnedTarget target = ApplicationSupport.PinnedTarget.capture("Trade.Helper", //$NON-NLS-1$
            extension, new FakeDependentProjects().dependent(extension, trade), false);
        ApplicationOwner listed = new ApplicationOwner(trade, "Trade", null, List.of()); //$NON-NLS-1$
        target.owner(listed, () -> {
            throw new AssertionError("the read-free re-check reads nothing"); //$NON-NLS-1$
        });

        assertNull(target.recheckWithoutRead(null));
        assertEquals("Trade", target.inheritedFromProject()); //$NON-NLS-1$
    }

    /** Codex round 8 on #1074 (4747447654): an application chosen by a rule is chosen again after every wait. */
    @Test
    public void testAnApplicationSelectedByARuleIsSelectedAgainAfterAWait()
    {
        IProject trade = project("Trade", true); //$NON-NLS-1$
        IProject extension = project("Trade.Helper", true); //$NON-NLS-1$
        IApplication first = mock(IApplication.class);
        when(first.getId()).thenReturn("Infobase.Trade"); //$NON-NLS-1$
        IApplication second = mock(IApplication.class);
        when(second.getId()).thenReturn("Infobase.Trade.Test"); //$NON-NLS-1$
        ApplicationSupport.PinnedTarget target = ApplicationSupport.PinnedTarget.capture("Trade.Helper", //$NON-NLS-1$
            extension, new FakeDependentProjects().dependent(extension, trade), false);
        ApplicationOwner listed = new ApplicationOwner(trade, "Trade", null, List.of(first, second)); //$NON-NLS-1$
        target.owner(listed, () -> listed);
        String[] defaultNow = {"Infobase.Trade"}; //$NON-NLS-1$
        int[] runs = {0};
        target.application("Infobase.Trade", () -> { //$NON-NLS-1$
            runs[0]++;
            return defaultNow[0];
        });
        assertNull("the default is unchanged", target.recheck(null)); //$NON-NLS-1$

        // The default moves to the other application while the call waits; the first one stays registered.
        defaultNow[0] = "Infobase.Trade.Test"; //$NON-NLS-1$
        String moved = target.recheck(null);
        String cached = target.recheckWithoutRead(null);
        defaultNow[0] = null;
        String none = target.recheck(null);

        assertNotNull("the selected id is still listed, but a fresh call would act on another one", moved); //$NON-NLS-1$
        assertTrue(moved, moved.contains("was 'Infobase.Trade'")); //$NON-NLS-1$
        assertTrue(moved, moved.contains("now gives 'Infobase.Trade.Test'")); //$NON-NLS-1$
        assertTrue(moved, moved.contains("for project 'Trade'")); //$NON-NLS-1$
        assertEquals("the read-free re-check keeps the last selection", moved, cached); //$NON-NLS-1$
        assertTrue(none, none.contains("now gives no application")); //$NON-NLS-1$
        assertEquals("only recheck() runs the rule", 3, runs[0]); //$NON-NLS-1$
    }

    /** A selection rule that cannot run selected nothing: refused, also for a configuration project. */
    @Test
    public void testASelectionRuleThatFailsIsRefusedForAConfigurationProjectToo()
    {
        IProject trade = project("Trade", true); //$NON-NLS-1$
        ApplicationSupport.PinnedTarget target = ApplicationSupport.PinnedTarget.capture("Trade", trade, //$NON-NLS-1$
            new FakeDependentProjects(), false);
        boolean[] fail = {false};
        target.application("Infobase.Trade", () -> { //$NON-NLS-1$
            if (fail[0])
            {
                throw new IllegalStateException("registry unavailable"); //$NON-NLS-1$
            }
            return "Infobase.Trade"; //$NON-NLS-1$
        });
        assertNull(target.recheck(null));

        fail[0] = true;
        String refusal = target.recheck(null);

        assertNotNull(refusal);
        assertTrue(refusal, refusal.contains("now gives no application (or could not run)")); //$NON-NLS-1$
    }

    /** An application the caller named is not re-selected: only its presence among the owner's is confirmed. */
    @Test
    public void testANamedApplicationIsOnlyLookedUpAmongTheOwners()
    {
        IProject trade = project("Trade", true); //$NON-NLS-1$
        IProject extension = project("Trade.Helper", true); //$NON-NLS-1$
        IApplication named = mock(IApplication.class);
        when(named.getId()).thenReturn("Infobase.Trade"); //$NON-NLS-1$
        ApplicationSupport.PinnedTarget target = ApplicationSupport.PinnedTarget.capture("Trade.Helper", //$NON-NLS-1$
            extension, new FakeDependentProjects().dependent(extension, trade), false);
        ApplicationOwner listed = new ApplicationOwner(trade, "Trade", null, List.of(named)); //$NON-NLS-1$
        ApplicationOwner emptied = new ApplicationOwner(trade, "Trade", null, List.of()); //$NON-NLS-1$
        ApplicationOwner[] now = {listed};
        target.owner(listed, () -> now[0]);
        target.application("Infobase.Trade"); //$NON-NLS-1$
        assertNull(target.recheck(null));

        now[0] = emptied;
        String refusal = target.recheck(null);

        assertNotNull(refusal);
        assertTrue(refusal, refusal.contains("no longer among the applications of project 'Trade'")); //$NON-NLS-1$
    }
}
