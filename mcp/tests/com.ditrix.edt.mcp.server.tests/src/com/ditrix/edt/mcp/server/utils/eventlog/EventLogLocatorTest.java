/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.eventlog;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.AllowedRootsFixture;

import com._1c.g5.v8.dt.platform.services.model.FileConnectionString;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.services.model.ServerConnectionString;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBaseProject;
import com.ditrix.edt.mcp.server.utils.FakeDependentProjects;
import com.ditrix.edt.mcp.server.utils.StandaloneServerSupport;
import com.ditrix.edt.mcp.server.utils.eventlog.EventLogLocator.Resolution;
import com.ditrix.edt.mcp.server.utils.eventlog.EventLogLocator.SelectResult;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.e1c.g5.dt.applications.IApplicationType;
import com.e1c.g5.dt.applications.infobases.IInfobaseApplication;

/**
 * Headless unit tests for {@link EventLogLocator}. They exercise the pure resolution seams
 * (log-dir override, infobase-application selection, connection-string &rarr; {@code 1Cv8Log})
 * with mocked connection strings and real temporary directories. The full live path
 * ({@code ApplicationSupport.resolveManager} &rarr; {@code getApplications}) needs a running EDT and
 * is covered by the e2e suite.
 */
public class EventLogLocatorTest
{
    @org.junit.ClassRule
    public static final AllowedRootsFixture ALLOWED_ROOTS = new AllowedRootsFixture();

    private static final String LGF = "1Cv8.lgf"; //$NON-NLS-1$

    // ==================== FILE resolution ====================

    @Test
    public void testFileInfobaseResolvesLogDir() throws IOException
    {
        Path infobaseDir = Files.createTempDirectory("evlog-file"); //$NON-NLS-1$
        Path logDir = infobaseDir.resolve(EventLogLocator.LOG_DIR_NAME);
        Files.createDirectories(logDir);
        Files.createFile(logDir.resolve(LGF));

        Resolution res = EventLogLocator.fromInfobaseReference(fileRef(infobaseDir.toString()));

        assertNull("a file infobase with a 1Cv8Log must resolve", res.getError()); //$NON-NLS-1$
        assertNotNull(res.getLogDir());
        assertEquals(logDir.toAbsolutePath(), res.getLogDir().toAbsolutePath());
        assertEquals(EventLogLocator.TYPE_FILE, res.getInfobaseType());
    }

    @Test
    public void testFileInfobaseWithNoLogDirNamesResolvedPath() throws IOException
    {
        Path infobaseDir = Files.createTempDirectory("evlog-nolog"); //$NON-NLS-1$
        // Deliberately do NOT create the 1Cv8Log subdirectory.

        Resolution res = EventLogLocator.fromInfobaseReference(fileRef(infobaseDir.toString()));

        assertError(res);
        assertContains(res, EventLogLocator.LOG_DIR_NAME);
        assertContains(res, "No event log directory"); //$NON-NLS-1$
        assertContains(res, "logDir"); //$NON-NLS-1$
    }

    @Test
    public void testFileInfobaseWithBlankPathIsActionableError()
    {
        Resolution res = EventLogLocator.fromInfobaseReference(fileRef("   ")); //$NON-NLS-1$

        assertError(res);
        assertContains(res, "logDir"); //$NON-NLS-1$
    }

    // ==================== SERVER resolution ====================

    @Test
    public void testServerInfobaseAsksForLogDir()
    {
        ServerConnectionString scs = mock(ServerConnectionString.class);
        when(scs.getReference()).thenReturn("Accounting"); //$NON-NLS-1$
        when(scs.getServer()).thenReturn("app-srv-1"); //$NON-NLS-1$
        InfobaseReference ref = mock(InfobaseReference.class);
        when(ref.getConnectionString()).thenReturn(scs);

        Resolution res = EventLogLocator.fromInfobaseReference(ref);

        assertError(res);
        assertContains(res, "SERVER"); //$NON-NLS-1$
        assertContains(res, "logDir"); //$NON-NLS-1$
        // Must name the concrete infobase/server so the caller knows which log to point at,
        // and must NOT guess a default srvinfo path.
        assertContains(res, "Accounting"); //$NON-NLS-1$
        assertContains(res, "app-srv-1"); //$NON-NLS-1$
        assertFalse("must not hardcode a default srvinfo path", //$NON-NLS-1$
            res.getError().contains("srvinfo\\\\") || res.getError().contains("/opt/1cv8")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testNullConnectionStringIsActionableError()
    {
        InfobaseReference ref = mock(InfobaseReference.class);
        when(ref.getConnectionString()).thenReturn(null);

        Resolution res = EventLogLocator.fromInfobaseReference(ref);

        assertError(res);
        assertContains(res, "logDir"); //$NON-NLS-1$
    }

    // ==================== logDir override ====================

    @Test
    public void testLogDirOverrideResolves() throws IOException
    {
        // The override points AT an existing 1Cv8Log directory.
        Path logDir = Files.createTempDirectory("evlog-override"); //$NON-NLS-1$

        Resolution res = EventLogLocator.fromLogDirOverride(AllowedRootsFixture.rooted(logDir));

        assertNull("a valid override must resolve", res.getError()); //$NON-NLS-1$
        assertEquals(logDir.toAbsolutePath(), res.getLogDir().toAbsolutePath());
        assertEquals(EventLogLocator.TYPE_OVERRIDE, res.getInfobaseType());
    }

    @Test
    public void testLogDirOverrideShortCircuitsResolutionInResolve() throws IOException
    {
        // With an override, projectName/applicationId are ignored and no EDT services are touched.
        Path logDir = Files.createTempDirectory("evlog-override-resolve"); //$NON-NLS-1$

        Resolution res = EventLogLocator.resolve("IgnoredProject", "ignoredApp", AllowedRootsFixture.rooted(logDir)); //$NON-NLS-1$ //$NON-NLS-2$

        assertNull("the override must short-circuit to a resolved log", res.getError()); //$NON-NLS-1$
        assertEquals(logDir.toAbsolutePath(), res.getLogDir().toAbsolutePath());
        assertEquals(EventLogLocator.TYPE_OVERRIDE, res.getInfobaseType());
    }

    @Test
    public void testLogDirOverrideMissingDirNamesPath()
    {
        String missing = new java.io.File(System.getProperty("java.io.tmpdir"), //$NON-NLS-1$
            "evlog-does-not-exist-" + System.nanoTime()).getAbsolutePath(); //$NON-NLS-1$

        Resolution res = EventLogLocator.fromLogDirOverride(AllowedRootsFixture.rooted(java.nio.file.Path.of(missing)));

        assertError(res);
        assertContains(res, "No event log directory"); //$NON-NLS-1$
    }

    @Test
    public void testResolveWithoutProjectOrOverrideIsActionableError()
    {
        Resolution res = EventLogLocator.resolve(null, null, null);

        assertError(res);
        assertContains(res, "projectName is required"); //$NON-NLS-1$
        assertContains(res, "logDir"); //$NON-NLS-1$
    }

    @Test
    public void testResolveWithBlankOverrideFallsBackToProjectRequirement()
    {
        // A blank override must NOT short-circuit; with no project it names the missing projectName.
        Resolution res = EventLogLocator.resolve(null, null, "   "); //$NON-NLS-1$

        assertError(res);
        assertContains(res, "projectName is required"); //$NON-NLS-1$
    }

    // ==================== Infobase-application selection ====================

    @Test
    public void testSelectSingleInfobaseNeedsNoApplicationId()
    {
        IInfobaseApplication ib = infobaseApp("ib-1"); //$NON-NLS-1$

        SelectResult res = EventLogLocator.selectInfobase(
            Collections.singletonList(ib), null, "Proj"); //$NON-NLS-1$

        assertNull("a lone infobase must select without error", res.errorJson); //$NON-NLS-1$
        assertSame(ib, res.app);
    }

    @Test
    public void testSelectByApplicationIdPicksTheMatch()
    {
        IInfobaseApplication ib1 = infobaseApp("ib-1"); //$NON-NLS-1$
        IInfobaseApplication ib2 = infobaseApp("ib-2"); //$NON-NLS-1$

        SelectResult res = EventLogLocator.selectInfobase(
            Arrays.asList(ib1, ib2), "ib-2", "Proj"); //$NON-NLS-1$ //$NON-NLS-2$

        assertNull(res.errorJson);
        assertSame(ib2, res.app);
    }

    @Test
    public void testMultipleInfobasesWithoutApplicationIdIsAmbiguityError()
    {
        IInfobaseApplication ib1 = infobaseApp("ib-alpha"); //$NON-NLS-1$
        IInfobaseApplication ib2 = infobaseApp("ib-beta"); //$NON-NLS-1$

        SelectResult res = EventLogLocator.selectInfobase(
            Arrays.asList(ib1, ib2), null, "Proj"); //$NON-NLS-1$

        assertNotNull("ambiguity must be an error", res.errorJson); //$NON-NLS-1$
        assertTrue(res.errorJson.contains("\"success\":false")); //$NON-NLS-1$
        assertTrue("must ask for applicationId", res.errorJson.contains("applicationId")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("must list the first candidate id", res.errorJson.contains("ib-alpha")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("must list the second candidate id", res.errorJson.contains("ib-beta")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testUnknownApplicationIdIsActionableError()
    {
        IInfobaseApplication ib1 = infobaseApp("ib-1"); //$NON-NLS-1$

        SelectResult res = EventLogLocator.selectInfobase(
            Collections.singletonList(ib1), "nope", "Proj"); //$NON-NLS-1$ //$NON-NLS-2$

        assertNotNull(res.errorJson);
        assertTrue("must name the bad id", res.errorJson.contains("nope")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("must steer to get_applications", //$NON-NLS-1$
            res.errorJson.contains("get_applications")); //$NON-NLS-1$
    }

    @Test
    public void testNoInfobaseApplicationsIsActionableError()
    {
        SelectResult res = EventLogLocator.selectInfobase(
            Collections.emptyList(), null, "Proj"); //$NON-NLS-1$

        assertNotNull(res.errorJson);
        assertTrue("must explain no infobase", //$NON-NLS-1$
            res.errorJson.contains("No infobase applications")); //$NON-NLS-1$
        assertTrue("must offer the logDir escape hatch", res.errorJson.contains("logDir")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ==================== #1056: an extension project resolves to its base project ====================

    private static IProject namedProject(String name)
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(name);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        return project;
    }

    @Test
    public void testAnExtensionReadsTheLogOfItsBaseProjectInfobase() throws IOException
    {
        Path infobaseDir = Files.createTempDirectory("evlog-ext"); //$NON-NLS-1$
        Path logDir = infobaseDir.resolve(EventLogLocator.LOG_DIR_NAME);
        Files.createDirectories(logDir);
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        IInfobaseApplication infobase = infobaseApp("ib-1"); //$NON-NLS-1$
        InfobaseReference infobaseRef = fileRef(infobaseDir.toString());
        when(infobase.getInfobase()).thenReturn(infobaseRef);
        when(manager.getApplications(extension)).thenReturn(Collections.emptyList());
        when(manager.getApplications(trade)).thenReturn(List.of(infobase));

        Resolution res = EventLogLocator.resolveFromProject(manager, extension, "Trade.Helper", null, //$NON-NLS-1$
            60_000L, new FakeDependentProjects().dependent(extension, trade));

        assertNull("the base project's infobase must be read through the extension name", res.getError()); //$NON-NLS-1$
        assertEquals(logDir.toAbsolutePath(), res.getLogDir().toAbsolutePath());
        assertEquals("Trade", res.getInheritedFromProject()); //$NON-NLS-1$
    }

    @Test
    public void testAProjectWithItsOwnInfobaseDoesNotInherit() throws IOException
    {
        Path infobaseDir = Files.createTempDirectory("evlog-own"); //$NON-NLS-1$
        Files.createDirectories(infobaseDir.resolve(EventLogLocator.LOG_DIR_NAME));
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IInfobaseApplication infobase = infobaseApp("ib-1"); //$NON-NLS-1$
        InfobaseReference infobaseRef = fileRef(infobaseDir.toString());
        when(infobase.getInfobase()).thenReturn(infobaseRef);
        when(manager.getApplications(trade)).thenReturn(List.of(infobase));

        Resolution res = EventLogLocator.resolveFromProject(manager, trade, "Trade", null, 60_000L, //$NON-NLS-1$
            new FakeDependentProjects());

        assertNull(res.getError());
        assertNull(res.getInheritedFromProject());
    }

    @Test
    public void testAnUnlinkedExtensionIsRefusedNamingWhatWasNotRead()
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject extension = namedProject("Orphan.Ext"); //$NON-NLS-1$
        when(manager.getApplications(extension)).thenReturn(Collections.emptyList());

        Resolution res = EventLogLocator.resolveFromProject(manager, extension, "Orphan.Ext", null, //$NON-NLS-1$
            60_000L, new FakeDependentProjects().dependent(extension, null)
                .manifest(extension, DeclaredBaseProject.NONE, null));

        assertError(res);
        assertContains(res, "not linked to any base configuration project"); //$NON-NLS-1$
        assertContains(res, "No event log was read"); //$NON-NLS-1$
        assertContains(res, "logDir"); //$NON-NLS-1$
        assertFalse("the extension's empty own list is not the cause", //$NON-NLS-1$
            res.getError().contains("No infobase applications found")); //$NON-NLS-1$
    }

    @Test
    public void testASelectionFailureThroughTheExtensionNamesTheBaseProject()
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        when(manager.getApplications(extension)).thenReturn(Collections.emptyList());
        IInfobaseApplication first = infobaseApp("ib-1"); //$NON-NLS-1$
        IInfobaseApplication second = infobaseApp("ib-2"); //$NON-NLS-1$
        when(manager.getApplications(trade)).thenReturn(List.of(first, second));

        Resolution res = EventLogLocator.resolveFromProject(manager, extension, "Trade.Helper", null, //$NON-NLS-1$
            60_000L, new FakeDependentProjects().dependent(extension, trade));

        assertError(res);
        assertContains(res, "Project 'Trade' has 2 infobase applications"); //$NON-NLS-1$
        assertContains(res, "\"inheritedFromProject\":\"Trade\""); //$NON-NLS-1$
    }

    @Test
    public void testAServerInfobaseFailureThroughTheExtensionNamesTheBaseProject()
    {
        ServerConnectionString scs = mock(ServerConnectionString.class);
        when(scs.getReference()).thenReturn("Accounting"); //$NON-NLS-1$
        InfobaseReference ref = mock(InfobaseReference.class);
        when(ref.getConnectionString()).thenReturn(scs);
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        IInfobaseApplication infobase = infobaseApp("ib-1"); //$NON-NLS-1$
        when(infobase.getInfobase()).thenReturn(ref);
        when(manager.getApplications(extension)).thenReturn(Collections.emptyList());
        when(manager.getApplications(trade)).thenReturn(List.of(infobase));

        Resolution res = EventLogLocator.resolveFromProject(manager, extension, "Trade.Helper", null, //$NON-NLS-1$
            60_000L, new FakeDependentProjects().dependent(extension, trade));

        assertError(res);
        assertContains(res, "SERVER"); //$NON-NLS-1$
        assertContains(res, "\"inheritedFromProject\":\"Trade\""); //$NON-NLS-1$
    }

    // ==================== Standalone-server (wst-server) applications (#1052) ====================

    @Test
    public void testExplicitServerApplicationIdIsSelectedEvenWithAnInfobase()
    {
        IInfobaseApplication ib = infobaseApp("ib-1"); //$NON-NLS-1$
        IApplication server = serverApp("ServerApplication.Dev", null); //$NON-NLS-1$

        SelectResult res = EventLogLocator.selectInfobase(
            Arrays.<IApplication>asList(ib, server), "ServerApplication.Dev", "Proj"); //$NON-NLS-1$ //$NON-NLS-2$

        assertNull(res.errorJson);
        assertSame(server, res.app);
    }

    @Test
    public void testServerApplicationResolvesLogDirUnderDatabaseDirectory() throws IOException
    {
        Path dbDir = Files.createTempDirectory("evlog-wst"); //$NON-NLS-1$
        Path logDir = dbDir.resolve(EventLogLocator.LOG_DIR_NAME);
        Files.createDirectories(logDir);
        IApplication server = serverApp("ServerApplication.Dev", dbDir.toString()); //$NON-NLS-1$

        Resolution res = EventLogLocator.fromStandaloneServer(server);

        assertNull("a file-backed server with a 1Cv8Log must resolve", res.getError()); //$NON-NLS-1$
        assertEquals(logDir.toAbsolutePath(), res.getLogDir().toAbsolutePath());
        assertEquals(EventLogLocator.TYPE_STANDALONE_SERVER, res.getInfobaseType());
    }

    @Test
    public void testServerApplicationWithoutLogDirNamesResolvedPath() throws IOException
    {
        Path dbDir = Files.createTempDirectory("evlog-wst-nolog"); //$NON-NLS-1$

        Resolution res = EventLogLocator.fromStandaloneServer(serverApp("ServerApplication.Dev", dbDir.toString())); //$NON-NLS-1$

        assertError(res);
        assertContains(res, "No event log directory"); //$NON-NLS-1$
        assertContains(res, EventLogLocator.LOG_DIR_NAME);
    }

    @Test
    public void testServerApplicationWithoutFileDirectoryAsksForLogDir()
    {
        // An RDBMS-backed server: the database has no directory accessor at all.
        IApplication server = serverApp("ServerApplication.Dev", null); //$NON-NLS-1$

        Resolution res = EventLogLocator.fromStandaloneServer(server);

        assertError(res);
        assertContains(res, "logDir"); //$NON-NLS-1$
        assertContains(res, "ServerApplication.Dev"); //$NON-NLS-1$
    }

    @Test
    public void testServerApplicationWithUnreadableDirectoryAsksForLogDir() throws Exception
    {
        IWstApplication server = mock(IWstApplication.class);
        when(server.getId()).thenReturn("ServerApplication.Dev"); //$NON-NLS-1$
        when(server.getModule()).thenReturn(null);

        Resolution res = EventLogLocator.fromStandaloneServer(server);

        assertError(res);
        assertContains(res, "logDir"); //$NON-NLS-1$
    }

    @Test
    public void testNoApplicationIdWithAnInfobaseAndAServerIsAmbiguousListingBoth()
    {
        IInfobaseApplication ib = infobaseApp("ib-1"); //$NON-NLS-1$
        IApplication server = serverApp("ServerApplication.Dev", null); //$NON-NLS-1$

        SelectResult res = EventLogLocator.selectInfobase(
            Arrays.<IApplication>asList(server, ib), null, "Proj"); //$NON-NLS-1$

        assertNotNull("a mixed project must not silently pick the ordinary infobase", res.errorJson); //$NON-NLS-1$
        assertTrue(res.errorJson.contains("applicationId")); //$NON-NLS-1$
        assertTrue(res.errorJson.contains("ib-1")); //$NON-NLS-1$
        assertTrue(res.errorJson.contains("ServerApplication.Dev")); //$NON-NLS-1$
    }

    @Test
    public void testNoApplicationIdAndALoneInfobaseStillSelectsIt()
    {
        IInfobaseApplication ib = infobaseApp("ib-1"); //$NON-NLS-1$

        SelectResult res = EventLogLocator.selectInfobase(Collections.<IApplication>singletonList(ib), null,
            "Proj"); //$NON-NLS-1$

        assertNull(res.errorJson);
        assertSame(ib, res.app);
    }

    @Test
    public void testNoApplicationIdAndOnlyAServerSelectsTheServer()
    {
        IApplication server = serverApp("ServerApplication.Dev", null); //$NON-NLS-1$

        SelectResult res = EventLogLocator.selectInfobase(
            Collections.singletonList(server), null, "Proj"); //$NON-NLS-1$

        assertNull(res.errorJson);
        assertSame(server, res.app);
    }

    @Test
    public void testSeveralServersWithoutApplicationIdListTheirIds()
    {
        List<IApplication> apps = Arrays.asList(serverApp("ServerApplication.A", null), //$NON-NLS-1$
            serverApp("ServerApplication.B", null)); //$NON-NLS-1$

        SelectResult res = EventLogLocator.selectInfobase(apps, null, "Proj"); //$NON-NLS-1$

        assertNotNull(res.errorJson);
        assertTrue(res.errorJson.contains("applicationId")); //$NON-NLS-1$
        assertTrue(res.errorJson.contains("ServerApplication.A")); //$NON-NLS-1$
        assertTrue(res.errorJson.contains("ServerApplication.B")); //$NON-NLS-1$
    }

    @Test
    public void testSeveralInfobasesAndAServerAllAppearInTheAmbiguityList()
    {
        List<IApplication> apps = Arrays.<IApplication>asList(infobaseApp("ib-1"), infobaseApp("ib-2"), //$NON-NLS-1$ //$NON-NLS-2$
            serverApp("ServerApplication.Dev", null)); //$NON-NLS-1$

        SelectResult res = EventLogLocator.selectInfobase(apps, null, "Proj"); //$NON-NLS-1$

        assertNotNull(res.errorJson);
        assertTrue(res.errorJson.contains("ib-1")); //$NON-NLS-1$
        assertTrue(res.errorJson.contains("ib-2")); //$NON-NLS-1$
        assertTrue(res.errorJson.contains("ServerApplication.Dev")); //$NON-NLS-1$
    }

    @Test
    public void testSeveralOrdinaryInfobasesOnlyKeepTheInfobaseWording()
    {
        SelectResult res = EventLogLocator.selectInfobase(
            Arrays.<IApplication>asList(infobaseApp("ib-1"), infobaseApp("ib-2")), null, "Proj"); //$NON-NLS-1$ //$NON-NLS-2$

        assertNotNull(res.errorJson);
        assertTrue(res.errorJson.contains("2 infobase applications")); //$NON-NLS-1$
    }

    @Test
    public void testServedDatabaseDirIsNotTrimmed() throws Exception
    {
        // A trailing blank can be part of a real directory name; every caller (get_event_log, the delete
        // co-owner check) must see the same raw value, or two servers on "<dir> " stop looking shared.
        IApplication server = serverApp("ServerApplication.Dev", "/data/ib "); //$NON-NLS-1$ //$NON-NLS-2$

        // On Windows a raw trailing space makes the path invalid. Trimming it would
        // silently select another database, so check the rejected input on that provider.
        try
        {
            Path.of("/data/ib ");
        }
        catch (java.nio.file.InvalidPathException unsupported)
        {
            var refusal = org.junit.Assert.assertThrows(java.nio.file.InvalidPathException.class,
                () -> StandaloneServerSupport.servedDatabaseDirOrThrow(server));
            assertEquals("/data/ib ", refusal.getInput());
            return;
        }
        Path dir = StandaloneServerSupport.servedDatabaseDirOrThrow(server);

        assertNotNull(dir);
        assertEquals("/data/ib ", dir.toString()); //$NON-NLS-1$
    }

    @Test
    public void testServerApplicationLogDirKeepsTheTrailingBlankOfTheConfiguredPath() throws IOException
    {
        Path base = Files.createTempDirectory("evlog-wst-sp"); //$NON-NLS-1$
        Path dbDir;
        try
        {
            dbDir = base.resolve("ib "); //$NON-NLS-1$
        }
        catch (java.nio.file.InvalidPathException unsupported)
        {
            Path trimmed = base.resolve("ib");
            Files.createDirectories(trimmed.resolve(EventLogLocator.LOG_DIR_NAME));
            Resolution failed = EventLogLocator.fromStandaloneServer(
                serverApp("ServerApplication.Dev", trimmed + " "));
            assertError(failed);
            assertContains(failed, "Could not read the database directory");
            assertContains(failed, "pass logDir");
            return;
        }
        Files.createDirectories(dbDir.resolve(EventLogLocator.LOG_DIR_NAME));

        Resolution res = EventLogLocator.fromStandaloneServer(serverApp("ServerApplication.Dev", dbDir.toString())); //$NON-NLS-1$

        assertNull("the log of the directory named with a trailing blank must be found", res.getError()); //$NON-NLS-1$
        assertEquals(dbDir.resolve(EventLogLocator.LOG_DIR_NAME).toAbsolutePath(), res.getLogDir().toAbsolutePath());
    }

    @Test
    public void testNonServerNonInfobaseApplicationIsNotACandidate()
    {
        IApplication other = mock(IApplication.class);
        IApplicationType type = mock(IApplicationType.class);
        when(type.getId()).thenReturn("some.other.type"); //$NON-NLS-1$
        when(other.getType()).thenReturn(type);
        when(other.getId()).thenReturn("other-1"); //$NON-NLS-1$

        SelectResult res = EventLogLocator.selectInfobase(
            Collections.singletonList(other), "other-1", "Proj"); //$NON-NLS-1$ //$NON-NLS-2$

        assertNotNull(res.errorJson);
        assertTrue(res.errorJson.contains("not found")); //$NON-NLS-1$
    }

    // ==================== wst-server through the shared resolution path (#1052 + #1056) ====================

    @Test
    public void testAProjectWithItsOwnServerApplicationReadsItsLog() throws IOException
    {
        Path dbDir = Files.createTempDirectory("evlog-wst-own"); //$NON-NLS-1$
        Path logDir = dbDir.resolve(EventLogLocator.LOG_DIR_NAME);
        Files.createDirectories(logDir);
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IApplication server = serverApp("ServerApplication.Dev", dbDir.toString()); //$NON-NLS-1$
        when(manager.getApplications(trade)).thenReturn(List.of(server));

        Resolution res = EventLogLocator.resolveFromProject(manager, trade, "Trade", null, 60_000L, //$NON-NLS-1$
            new FakeDependentProjects());

        assertNull(res.getError());
        assertEquals(logDir.toAbsolutePath(), res.getLogDir().toAbsolutePath());
        assertEquals(EventLogLocator.TYPE_STANDALONE_SERVER, res.getInfobaseType());
        assertNull(res.getInheritedFromProject());
    }

    @Test
    public void testAnExtensionReadsTheLogOfItsBaseProjectServerApplication() throws IOException
    {
        Path dbDir = Files.createTempDirectory("evlog-wst-ext"); //$NON-NLS-1$
        Path logDir = dbDir.resolve(EventLogLocator.LOG_DIR_NAME);
        Files.createDirectories(logDir);
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        IApplication server = serverApp("ServerApplication.Dev", dbDir.toString()); //$NON-NLS-1$
        when(manager.getApplications(extension)).thenReturn(Collections.emptyList());
        when(manager.getApplications(trade)).thenReturn(List.of(server));

        Resolution res = EventLogLocator.resolveFromProject(manager, extension, "Trade.Helper", //$NON-NLS-1$
            "ServerApplication.Dev", 60_000L, new FakeDependentProjects().dependent(extension, trade)); //$NON-NLS-1$

        assertNull("the base project's server must be read through the extension name", res.getError()); //$NON-NLS-1$
        assertEquals(logDir.toAbsolutePath(), res.getLogDir().toAbsolutePath());
        assertEquals(EventLogLocator.TYPE_STANDALONE_SERVER, res.getInfobaseType());
        assertEquals("Trade", res.getInheritedFromProject()); //$NON-NLS-1$
    }

    @Test
    public void testAnInheritedRdbmsServerFailureNamesTheBaseProject()
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        IApplication server = serverApp("ServerApplication.Dev", null); //$NON-NLS-1$
        when(manager.getApplications(extension)).thenReturn(Collections.emptyList());
        when(manager.getApplications(trade)).thenReturn(List.of(server));

        Resolution res = EventLogLocator.resolveFromProject(manager, extension, "Trade.Helper", null, //$NON-NLS-1$
            60_000L, new FakeDependentProjects().dependent(extension, trade));

        assertError(res);
        assertContains(res, "not file-based"); //$NON-NLS-1$
        assertContains(res, "\"inheritedFromProject\":\"Trade\""); //$NON-NLS-1$
    }

    /** The pinned target is re-checked for a server application too: no directory of the old base is read. */
    @Test
    public void testAnExtensionRelinkedDuringTheBaseServerListingIsRefusedWithoutReadingTheServer()
        throws IOException
    {
        Path dbDir = Files.createTempDirectory("evlog-wst-relink"); //$NON-NLS-1$
        Files.createDirectories(dbDir.resolve(EventLogLocator.LOG_DIR_NAME));
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject other = namedProject("Other"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        IWstApplication server = (IWstApplication)serverApp("ServerApplication.Dev", dbDir.toString()); //$NON-NLS-1$
        List<IApplication> baseApplications = List.of(server);
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        when(manager.getApplications(extension)).thenReturn(Collections.emptyList());
        when(manager.getApplications(trade)).thenAnswer(invocation -> {
            dependents.dependent(extension, other); // EDT relinks the extension during the listing
            return baseApplications;
        });

        Resolution res = EventLogLocator.resolveFromProject(manager, extension, "Trade.Helper", null, //$NON-NLS-1$
            60_000L, dependents);

        assertError(res);
        assertContains(res, "changed from 'Trade' to 'Other'"); //$NON-NLS-1$
        assertContains(res, "No event log was read"); //$NON-NLS-1$
        verify(server, never()).getModule();
    }

    /** A configuration project with its own server application closed during the listing is refused. */
    @Test
    public void testAProjectClosedDuringItsOwnServerListingIsRefused() throws IOException
    {
        Path dbDir = Files.createTempDirectory("evlog-wst-closed"); //$NON-NLS-1$
        Files.createDirectories(dbDir.resolve(EventLogLocator.LOG_DIR_NAME));
        IApplicationManager manager = mock(IApplicationManager.class);
        AtomicBoolean open = new AtomicBoolean(true);
        IProject trade = mock(IProject.class);
        when(trade.getName()).thenReturn("Trade"); //$NON-NLS-1$
        when(trade.exists()).thenReturn(true);
        when(trade.isOpen()).thenAnswer(invocation -> open.get());
        IWstApplication server = (IWstApplication)serverApp("ServerApplication.Dev", dbDir.toString()); //$NON-NLS-1$
        List<IApplication> ownApplications = List.of(server);
        when(manager.getApplications(trade)).thenAnswer(invocation -> {
            open.set(false); // the project is closed while its applications are listed
            return ownApplications;
        });

        Resolution res = EventLogLocator.resolveFromProject(manager, trade, "Trade", null, 60_000L, //$NON-NLS-1$
            new FakeDependentProjects());

        assertError(res);
        assertContains(res, "Project 'Trade' is no longer open"); //$NON-NLS-1$
        assertContains(res, "No event log was read"); //$NON-NLS-1$
        verify(server, never()).getModule();
    }

    // ==================== helpers ====================

    /** A wst-server application exposing {@code getModule()} the way the platform's server application does. */
    public interface IWstApplication extends IApplication
    {
        Object getModule();
    }

    /** Stand-ins for the platform's server configuration chain, read reflectively by the shared helper. */
    public static class FakeModule
    {
        private final Object configuration;

        FakeModule(Object configuration)
        {
            this.configuration = configuration;
        }

        public Object getStandaloneServerConfiguration()
        {
            return configuration;
        }
    }

    /** A server configuration holding a database. */
    public static class FakeConfiguration
    {
        private final Object database;

        FakeConfiguration(Object database)
        {
            this.database = database;
        }

        public Object getDatabase()
        {
            return database;
        }
    }

    /** A file database: carries a directory accessor. */
    public static class FakeFileDatabase
    {
        private final String dir;

        FakeFileDatabase(String dir)
        {
            this.dir = dir;
        }

        public String getConfigDirectory()
        {
            return dir;
        }
    }

    /** A database without a directory accessor (RDBMS-backed). */
    public static class FakeRdbmsDatabase
    {
    }

    /** A wst-server application; a {@code null} directory means an RDBMS-backed database. */
    private static IApplication serverApp(String id, String databaseDir)
    {
        IWstApplication app = mock(IWstApplication.class);
        IApplicationType type = mock(IApplicationType.class);
        when(type.getId()).thenReturn(StandaloneServerSupport.WST_SERVER_APP_TYPE);
        when(app.getType()).thenReturn(type);
        when(app.getId()).thenReturn(id);
        Object database = databaseDir == null ? new FakeRdbmsDatabase() : new FakeFileDatabase(databaseDir);
        FakeModule module = new FakeModule(new FakeConfiguration(database));
        when(app.getModule()).thenReturn(module);
        return app;
    }

    private static InfobaseReference fileRef(String filePath)
    {
        FileConnectionString fcs = mock(FileConnectionString.class);
        when(fcs.getFile()).thenReturn(filePath);
        InfobaseReference ref = mock(InfobaseReference.class);
        when(ref.getConnectionString()).thenReturn(fcs);
        return ref;
    }

    /** #1056 audit: the extension is relinked while its base's applications are listed - no log of the old base. */
    @Test
    public void testAnExtensionRelinkedDuringTheBaseListingIsRefused() throws IOException
    {
        Path infobaseDir = Files.createTempDirectory("evlog-relink"); //$NON-NLS-1$
        Files.createDirectories(infobaseDir.resolve(EventLogLocator.LOG_DIR_NAME));
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject other = namedProject("Other"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        IInfobaseApplication infobase = infobaseApp("ib-1"); //$NON-NLS-1$
        InfobaseReference infobaseRef = fileRef(infobaseDir.toString());
        when(infobase.getInfobase()).thenReturn(infobaseRef);
        List<IInfobaseApplication> baseApplications = List.of(infobase);
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        when(manager.getApplications(extension)).thenReturn(Collections.emptyList());
        when(manager.getApplications(trade)).thenAnswer(invocation -> {
            dependents.dependent(extension, other); // EDT relinks the extension during the listing
            return baseApplications;
        });

        Resolution res = EventLogLocator.resolveFromProject(manager, extension, "Trade.Helper", null, //$NON-NLS-1$
            60_000L, dependents);

        assertError(res);
        assertContains(res, "changed from 'Trade' to 'Other'"); //$NON-NLS-1$
        assertContains(res, "No event log was read"); //$NON-NLS-1$
        assertContains(res, "\"inheritedFromProject\":\"Trade\""); //$NON-NLS-1$
    }

    /** #1074 review (3): the kind is pinned BEFORE the listings - an extension turned plain during them is refused. */
    @Test
    public void testAnExtensionThatStopsBeingDependentDuringTheBaseListingIsRefused() throws IOException
    {
        Path infobaseDir = Files.createTempDirectory("evlog-kind"); //$NON-NLS-1$
        Files.createDirectories(infobaseDir.resolve(EventLogLocator.LOG_DIR_NAME));
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        IInfobaseApplication infobase = infobaseApp("ib-1"); //$NON-NLS-1$
        InfobaseReference ref = fileRef(infobaseDir.toString());
        when(infobase.getInfobase()).thenReturn(ref);
        List<IInfobaseApplication> baseApplications = List.of(infobase);
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        when(manager.getApplications(extension)).thenReturn(Collections.emptyList());
        when(manager.getApplications(trade)).thenAnswer(invocation -> {
            dependents.notDependent(extension); // the extension nature goes away during the listing
            return baseApplications;
        });

        Resolution res = EventLogLocator.resolveFromProject(manager, extension, "Trade.Helper", null, //$NON-NLS-1$
            60_000L, dependents);

        assertError(res);
        assertContains(res, "The kind of project 'Trade.Helper'"); //$NON-NLS-1$
        assertContains(res, "No event log was read"); //$NON-NLS-1$
    }

    private static IInfobaseApplication infobaseApp(String id)
    {
        IInfobaseApplication ib = mock(IInfobaseApplication.class);
        when(ib.getId()).thenReturn(id);
        return ib;
    }

    private static void assertError(Resolution res)
    {
        assertNotNull(res);
        assertNotNull("an error result must carry error JSON", res.getError()); //$NON-NLS-1$
        assertNull("an error result has no logDir", res.getLogDir()); //$NON-NLS-1$
        assertTrue("error JSON must be a ToolResult error", //$NON-NLS-1$
            res.getError().contains("\"success\":false")); //$NON-NLS-1$
    }

    private static void assertContains(Resolution res, String needle)
    {
        assertTrue("error must mention '" + needle + "': " + res.getError(), //$NON-NLS-1$ //$NON-NLS-2$
            res.getError().contains(needle));
    }

    /** Codex round 8 on #1074 (4747447630): relinked while the extension's OWN applications are listed. */
    @Test
    public void testAnExtensionRelinkedDuringItsOwnListingIsRefused() throws IOException
    {
        Path infobaseDir = Files.createTempDirectory("evlog-relink-own"); //$NON-NLS-1$
        Files.createDirectories(infobaseDir.resolve(EventLogLocator.LOG_DIR_NAME));
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject other = namedProject("Other"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        IInfobaseApplication infobase = infobaseApp("ib-other"); //$NON-NLS-1$
        InfobaseReference infobaseRef = fileRef(infobaseDir.toString());
        when(infobase.getInfobase()).thenReturn(infobaseRef);
        List<IInfobaseApplication> otherApplications = List.of(infobase);
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        when(manager.getApplications(extension)).thenAnswer(invocation -> {
            dependents.dependent(extension, other); // EDT relinks the extension during its own listing
            return Collections.emptyList();
        });
        when(manager.getApplications(other)).thenAnswer(invocation -> otherApplications);

        Resolution res = EventLogLocator.resolveFromProject(manager, extension, "Trade.Helper", null, //$NON-NLS-1$
            60_000L, dependents);

        assertError(res);
        assertContains(res, "was 'Trade' when the call was routed"); //$NON-NLS-1$
        assertContains(res, "read from 'Other'"); //$NON-NLS-1$
        assertContains(res, "No event log was read"); //$NON-NLS-1$
    }

    /**
     * Codex on #1074 (4748349957): a project with an application of its own is listed behind a bounded wait
     * too, so the pin taken before the listing is confirmed for it as well - here the project closes meanwhile.
     */
    @Test
    public void testAProjectClosedDuringItsOwnListingIsRefused() throws IOException
    {
        Path infobaseDir = Files.createTempDirectory("evlog-closed-own"); //$NON-NLS-1$
        Files.createDirectories(infobaseDir.resolve(EventLogLocator.LOG_DIR_NAME));
        IApplicationManager manager = mock(IApplicationManager.class);
        java.util.concurrent.atomic.AtomicBoolean open = new java.util.concurrent.atomic.AtomicBoolean(true);
        IProject trade = mock(IProject.class);
        when(trade.getName()).thenReturn("Trade"); //$NON-NLS-1$
        when(trade.exists()).thenReturn(true);
        when(trade.isOpen()).thenAnswer(invocation -> open.get());
        IInfobaseApplication infobase = infobaseApp("ib-1"); //$NON-NLS-1$
        InfobaseReference infobaseRef = fileRef(infobaseDir.toString());
        when(infobase.getInfobase()).thenReturn(infobaseRef);
        List<IInfobaseApplication> ownApplications = List.of(infobase);
        when(manager.getApplications(trade)).thenAnswer(invocation -> {
            open.set(false); // the project is closed while its applications are listed
            return ownApplications;
        });

        Resolution res = EventLogLocator.resolveFromProject(manager, trade, "Trade", null, 60_000L, //$NON-NLS-1$
            new FakeDependentProjects());

        assertError(res);
        assertContains(res, "Project 'Trade' is no longer open"); //$NON-NLS-1$
        assertContains(res, "No event log was read"); //$NON-NLS-1$
    }

    /** Codex on #1074 (4748349957): an extension that keeps its own application, relinked during its listing. */
    @Test
    public void testAnExtensionWithItsOwnInfobaseRelinkedDuringTheListingIsRefused() throws IOException
    {
        Path infobaseDir = Files.createTempDirectory("evlog-own-relink"); //$NON-NLS-1$
        Files.createDirectories(infobaseDir.resolve(EventLogLocator.LOG_DIR_NAME));
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject other = namedProject("Other"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        IInfobaseApplication infobase = infobaseApp("ib-own"); //$NON-NLS-1$
        InfobaseReference infobaseRef = fileRef(infobaseDir.toString());
        when(infobase.getInfobase()).thenReturn(infobaseRef);
        List<IInfobaseApplication> ownApplications = List.of(infobase);
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        when(manager.getApplications(extension)).thenAnswer(invocation -> {
            dependents.dependent(extension, other); // EDT relinks the extension during its own listing
            return ownApplications;
        });

        Resolution res = EventLogLocator.resolveFromProject(manager, extension, "Trade.Helper", null, //$NON-NLS-1$
            60_000L, dependents);

        assertError(res);
        assertContains(res, "changed from 'Trade' to 'Other'"); //$NON-NLS-1$
        assertContains(res, "No event log was read"); //$NON-NLS-1$
        assertFalse("the application is the extension's own: nothing was inherited", //$NON-NLS-1$
            res.getError().contains("inheritedFromProject")); //$NON-NLS-1$
    }

    /** Codex on #1074 (4748349957): an extension with its own application that changes kind during its listing. */
    @Test
    public void testAnExtensionWithItsOwnInfobaseThatChangesKindDuringTheListingIsRefused() throws IOException
    {
        Path infobaseDir = Files.createTempDirectory("evlog-own-kind"); //$NON-NLS-1$
        Files.createDirectories(infobaseDir.resolve(EventLogLocator.LOG_DIR_NAME));
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        IInfobaseApplication infobase = infobaseApp("ib-own"); //$NON-NLS-1$
        InfobaseReference infobaseRef = fileRef(infobaseDir.toString());
        when(infobase.getInfobase()).thenReturn(infobaseRef);
        List<IInfobaseApplication> ownApplications = List.of(infobase);
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        when(manager.getApplications(extension)).thenAnswer(invocation -> {
            dependents.notDependent(extension); // the extension nature goes away during the listing
            return ownApplications;
        });

        Resolution res = EventLogLocator.resolveFromProject(manager, extension, "Trade.Helper", null, //$NON-NLS-1$
            60_000L, dependents);

        assertError(res);
        assertContains(res, "The kind of project 'Trade.Helper'"); //$NON-NLS-1$
        assertContains(res, "No event log was read"); //$NON-NLS-1$
    }

    /** The unchanged case: an extension with its own application still reads its own log, nothing inherited. */
    @Test
    public void testAnExtensionWithItsOwnInfobaseReadsItsOwnLog() throws IOException
    {
        Path infobaseDir = Files.createTempDirectory("evlog-own-ext"); //$NON-NLS-1$
        Path logDir = infobaseDir.resolve(EventLogLocator.LOG_DIR_NAME);
        Files.createDirectories(logDir);
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        IInfobaseApplication infobase = infobaseApp("ib-own"); //$NON-NLS-1$
        InfobaseReference infobaseRef = fileRef(infobaseDir.toString());
        when(infobase.getInfobase()).thenReturn(infobaseRef);
        List<IInfobaseApplication> ownApplications = List.of(infobase);
        when(manager.getApplications(extension)).thenAnswer(invocation -> ownApplications);

        Resolution res = EventLogLocator.resolveFromProject(manager, extension, "Trade.Helper", null, //$NON-NLS-1$
            60_000L, new FakeDependentProjects().dependent(extension, trade));

        assertNull(res.getError());
        assertEquals(logDir.toAbsolutePath(), res.getLogDir().toAbsolutePath());
        assertNull(res.getInheritedFromProject());
    }
}
