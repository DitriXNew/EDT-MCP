/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.tools.exportxml.ExportSupport;
import com.ditrix.edt.mcp.server.tools.exportxml.XmlExport;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.AllowedRootsFixture;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;

import com._1c.g5.v8.dt.core.platform.IExternalObjectProject;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com.ditrix.edt.mcp.server.ActivatorSwap;

import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.protocol.InputSchemaCompactor;
import com.ditrix.edt.mcp.server.utils.BinaryToXmlConverter;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Lightweight tests for {@link ExportConfigurationToXmlTool} that exercise tool
 * metadata, JSON schema, and the argument/path-validation guards that fire BEFORE
 * any EDT CLI access — so they run headless.
 * <p>
 * {@code execute()} requires {@code projectName} + {@code outputPath} up front, then
 * does a filesystem check ("outputPath exists but is not a directory") that touches
 * only {@code java.nio.file}, not EDT, then resolves the project (an unresolved name
 * yields a value-naming "Project not found" error before the CLI API is touched). The
 * real export needs a live workspace and is covered by the E2E suite.
 */
public class ExportConfigurationToXmlToolTest
{
    @org.junit.ClassRule
    public static final AllowedRootsFixture ALLOWED_ROOTS = new AllowedRootsFixture();

    @Test
    public void testPopulatedDestinationIsReplacedWithARewrittenRoot() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.ROOT_FILE))
        {
            Path root = seedRoot(attempt);
            FileTime before = Files.getLastModifiedTime(root);
            Files.writeString(attempt.output.resolve("ConfigDumpInfo.xml"), "old child"); //$NON-NLS-1$ //$NON-NLS-2$
            String result = attempt.execute();
            assertTrue(result, result.contains("status: success")); //$NON-NLS-1$
            assertEquals("<Metadata/>", Files.readString(root)); //$NON-NLS-1$
            assertTrue(Files.getLastModifiedTime(root).compareTo(before) > 0);
            assertFalse(Files.exists(attempt.output.resolve("ConfigDumpInfo.xml"))); //$NON-NLS-1$
            assertEquals(1, attempt.api.calls);
        }
    }

    @Test
    public void testPreexistingRootCannotProveAnEmptyAttempt() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.NOTHING))
        {
            Path root = seedRoot(attempt);
            FileTime before = Files.getLastModifiedTime(root);
            assertUnpublishedAttempts(attempt, attempt.execute());
            assertEquals("<OldMetadata/>", Files.readString(root)); //$NON-NLS-1$
            assertEquals(before, Files.getLastModifiedTime(root));
        }
    }

    private void assertUnpublishedAttempts(ExportAttempt attempt, String result)
    {
        JsonObject error = JsonParser.parseString(result).getAsJsonObject();
        assertFalse(result, error.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result, result.contains("attempted twice")); //$NON-NLS-1$
        assertTrue(result, error.get("error").getAsString()
            .contains("'" + AllowedRootsFixture.shown(attempt.output.resolve("Configuration.xml")) + "'"));
        assertFalse(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
        assertEquals(2, attempt.api.calls);
    }

    private Path seedRoot(ExportAttempt attempt) throws IOException
    {
        Path root = attempt.output.resolve("Configuration.xml"); //$NON-NLS-1$
        Files.writeString(root, "<OldMetadata/>"); //$NON-NLS-1$
        Files.setLastModifiedTime(root, FileTime.fromMillis(1_700_000_000_000L));
        return root;
    }

    @Test
    public void testNormallyReturningExportWithoutRootIsError() throws Exception
    {
        assertMissingRoot(ExportMode.NOTHING);
    }

    @Test
    public void testUnrelatedXmlDoesNotProveExportSuccess() throws Exception
    {
        assertMissingRoot(ExportMode.CHILD_XML);
    }

    @Test
    public void testDirectoryCreatedByTheExportIsNotRetriedNorProven() throws Exception
    {
        // The directory appears during the first attempt: the root now exists (not a file), so
        // there is no second export and the error is honest.
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.ROOT_DIRECTORY))
        {
            assertSingleCallError(attempt, attempt.execute());
        }
    }

    @Test
    public void testOldRootDirectoryDoesNotProveOrBlockNewAttempts() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.NOTHING))
        {
            Files.createDirectories(attempt.output.resolve("Configuration.xml"));
            String result = attempt.execute();
            assertUnpublishedAttempts(attempt, result);
            assertTrue(Files.isDirectory(attempt.output.resolve("Configuration.xml"))); //$NON-NLS-1$
        }
    }

    @Test
    public void testOldDanglingSymlinkRootDoesNotProveOrBlockNewAttempts() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.NOTHING))
        {
            try
            {
                Files.createSymbolicLink(attempt.output.resolve("Configuration.xml"),
                    attempt.output.resolve("no-such-target"));
            }
            catch (IOException | UnsupportedOperationException | SecurityException e)
            {
                org.junit.Assume.assumeNoException(e);
            }
            assertUnpublishedAttempts(attempt, attempt.execute());
            assertTrue(Files.isSymbolicLink(attempt.output.resolve("Configuration.xml"))); //$NON-NLS-1$
        }
    }

    private void assertSingleCallError(ExportAttempt attempt, String result)
    {
        JsonObject error = JsonParser.parseString(result).getAsJsonObject();
        assertFalse(result, error.get("success").getAsBoolean());
        String message = error.get("error").getAsString();
        assertTrue(message, message.contains("attempted once"));
        assertTrue(message, message.contains(AllowedRootsFixture.shown(attempt.output.resolve("Configuration.xml"))));
        assertEquals("A root that exists but is not a file is not retried", 1, attempt.api.calls);
    }

    @Test
    public void testInterruptDuringSettleSkipsTheSecondExportAndKeepsFlag() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.NOTHING, ExportMode.ROOT_FILE))
        {
            attempt.onSettle = () -> Thread.currentThread().interrupt();
            String result;
            result = attempt.execute();
            assertTrue(result, result.startsWith("{"));
            assertEquals(1, attempt.api.calls);
        }
    }

    @Test
    public void testRootAppearingDuringSettleIsTheFirstAttemptCompletion() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.NOTHING, ExportMode.ROOT_FILE))
        {
            // The first attempt finishes late: its root shows up while we wait. No second
            // export, and the late root is not turned into a baseline that could not be proven.
            attempt.onSettle = () -> {
                try
                {
                    Files.writeString(attempt.api.lastOutput.resolve("Configuration.xml"), "<Metadata/>"); //$NON-NLS-1$ //$NON-NLS-2$
                }
                catch (IOException e)
                {
                    throw new AssertionError(e);
                }
            };
            String result = attempt.execute();
            assertTrue(result, result.contains("status: success"));
            assertEquals(1, attempt.api.calls);
        }
    }

    @Test
    public void testNestedRootDoesNotProveRequestedDestinationWasExported() throws Exception
    {
        assertMissingRoot(ExportMode.NESTED_ROOT);
    }

    @Test
    public void testRootFileKeepsExistingSuccessResponse() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.ROOT_FILE))
        {
            String result = attempt.execute();
            assertTrue(result, result.contains("status: success"));
            assertTrue(result, result.contains("# Configuration exported to XML files"));
            assertTrue(result, result.contains(attempt.project.getName()));
            assertTrue(result, result.contains(AllowedRootsFixture.shown(attempt.output)));
            assertTrue(Files.isRegularFile(attempt.output.resolve("Configuration.xml")));
            assertEquals(1, attempt.api.calls);
            assertEquals("No wait precedes the first attempt", List.of("export"), attempt.events);
        }
    }

    private void assertMissingRoot(ExportMode mode) throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(mode))
        {
            String result = attempt.execute();
            assertTrue("An API return without a root must be a ToolResult error: " + result,
                result.startsWith("{"));
            JsonObject error = JsonParser.parseString(result).getAsJsonObject();
            assertFalse(error.get("success").getAsBoolean());
            String message = error.get("error").getAsString();
            assertTrue(message, message.contains(AllowedRootsFixture.shown(attempt.output.resolve("Configuration.xml"))));
            assertTrue(message, message.contains("EDT Error Log"));
            assertTrue(message, message.contains("preparation"));
            assertTrue(message, message.contains("retry"));
            assertTrue(message, message.contains("attempted twice"));
            assertEquals("A missing root is retried exactly once", 2, attempt.api.calls);
        }
    }

    @Test
    public void testPauseAndSettleRunOnlyBetweenTheTwoExports() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.NOTHING, ExportMode.ROOT_FILE))
        {
            String result = attempt.execute();
            assertTrue(result, result.contains("status: success"));
            assertEquals(List.of("export", "pause:" + XmlExport.RETRY_PAUSE_MS,
                "settle:" + XmlExport.RETRY_SETTLE_TIMEOUT_MS, "export"), attempt.events);
            assertEquals(750L, XmlExport.RETRY_PAUSE_MS);
            assertEquals(20_000L, XmlExport.RETRY_SETTLE_TIMEOUT_MS);
        }
    }

    @Test
    public void testInterruptedPauseSkipsTheRetry() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.NOTHING, ExportMode.ROOT_FILE))
        {
            attempt.pauseCompletes = false;
            String result;
            try
            {
                result = attempt.execute();
            }
            finally
            {
                Thread.interrupted();
            }
            assertTrue(result, result.startsWith("{"));
            assertEquals(1, attempt.api.calls);
            assertEquals(List.of("export", "pause:" + XmlExport.RETRY_PAUSE_MS),
                attempt.events);
        }
    }

    @Test
    public void testRetryPublishesOnlyItsOwnFiles() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.CHILD_XML, ExportMode.ROOT_FILE))
        {
            String result = attempt.execute();
            assertTrue(result, result.contains("status: success")); //$NON-NLS-1$
            assertEquals(2, attempt.api.calls);
            assertNotEquals(attempt.api.outputs.get(0), attempt.api.outputs.get(1));
            assertFalse(Files.exists(attempt.output.resolve("Catalog.xml"))); //$NON-NLS-1$
            assertTrue(Files.isRegularFile(attempt.output.resolve("Configuration.xml"))); //$NON-NLS-1$
            for (Path staging : attempt.api.outputs)
            {
                assertFalse(Files.exists(staging));
            }
        }
    }

    @Test
    public void testFinalErrorNamesNotReadyProjects() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.NOTHING))
        {
            attempt.notReady = List.of("ExternalObjects");
            String result = attempt.execute();
            String message = JsonParser.parseString(result).getAsJsonObject().get("error").getAsString();
            assertTrue(message, message.contains("ExternalObjects"));
            assertTrue(message, message.contains("EDT returned without writing root"));
        }
    }

    @Test
    public void testRegisteredExternalObjectExportWithUnreadableProjectDescription() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.EXTERNAL_PROCESSOR))
        {
            attempt.useRealProjectClassification = true;
            when(attempt.project.exists()).thenReturn(true);
            when(attempt.project.isOpen()).thenReturn(true);
            when(attempt.project.getDescription()).thenThrow(
                new CoreException(new Status(IStatus.ERROR, "org.eclipse.core.resources", "Unreadable description"))); //$NON-NLS-1$ //$NON-NLS-2$
            IV8ProjectManager manager = mock(IV8ProjectManager.class);
            when(manager.getProject(attempt.project)).thenReturn(mock(IExternalObjectProject.class));
            try (ActivatorSwap ignored = ActivatorSwap.install(a -> when(a.getV8ProjectManager()).thenReturn(manager)))
            {
                String answer = attempt.execute();
                assertTrue(answer, answer.contains("status: success")); //$NON-NLS-1$
                assertTrue(Files.isRegularFile(attempt.output.resolve("ExternalDataProcessors/Probe.xml"))); //$NON-NLS-1$
                assertEquals(1, attempt.api.calls);
                verify(attempt.project, never()).getDescription();
            }
        }
    }

    @Test
    public void testExternalObjectRootsPublishedInsteadOfConfigurationXml() throws Exception
    {
        for (ExportMode mode : List.of(ExportMode.EXTERNAL_PROCESSOR, ExportMode.EXTERNAL_REPORT))
        {
            try (ExportAttempt attempt = new ExportAttempt(mode))
            {
                attempt.externalObjects = true;
                assertTrue(attempt.execute().contains("status: success")); //$NON-NLS-1$
                assertEquals(1, attempt.api.calls);
                String type = mode == ExportMode.EXTERNAL_PROCESSOR ? "ExternalDataProcessors" : "ExternalReports"; //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(Files.isRegularFile(attempt.output.resolve(type).resolve("Probe.xml"))); //$NON-NLS-1$
                assertFalse(Files.exists(attempt.output.resolve("Configuration.xml"))); //$NON-NLS-1$
            }
        }
    }

    @Test
    public void testExternalObjectExportRejectsConfigurationRootAndNestedXml() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.ROOT_FILE, ExportMode.NESTED_EXTERNAL_XML))
        {
            attempt.externalObjects = true;
            String answer = attempt.execute();
            assertTrue(answer, answer.contains("root files ExternalDataProcessors/Probe.xml in")); //$NON-NLS-1$
            assertEquals(2, attempt.api.calls);
            assertFalse(Files.exists(attempt.output.resolve("ExternalReports"))); //$NON-NLS-1$
        }
    }

    @Test
    public void testExternalObjectExportRejectsConfigurationOnlyMetadataFolders() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.CONFIGURATION_METADATA_XML))
        {
            attempt.externalObjects = true;
            String answer = attempt.execute();
            assertTrue(answer, answer.contains("root files ExternalDataProcessors/Probe.xml in")); //$NON-NLS-1$
            assertEquals(2, attempt.api.calls);
            assertFalse(Files.exists(attempt.output.resolve("DataProcessors"))); //$NON-NLS-1$
            assertFalse(Files.exists(attempt.output.resolve("Reports"))); //$NON-NLS-1$
        }
    }

    @Test
    public void testExternalObjectExportProvesEveryModelRoot() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.EXTERNAL_BOTH))
        {
            attempt.externalObjects = true;
            attempt.rootAnswers = List.of(List.of("ExternalDataProcessors/Probe.xml", "ExternalReports/Probe.xml")); //$NON-NLS-1$ //$NON-NLS-2$
            String answer = attempt.execute();
            assertTrue(answer, answer.contains("status: success")); //$NON-NLS-1$
            assertTrue(answer, answer.contains("# External objects exported to XML files")); //$NON-NLS-1$
            assertTrue(answer, answer.contains("- Root files: ExternalDataProcessors/Probe.xml, ExternalReports/Probe.xml")); //$NON-NLS-1$
            assertTrue(Files.isRegularFile(attempt.output.resolve("ExternalReports/Probe.xml"))); //$NON-NLS-1$
            assertFalse(Files.exists(attempt.output.resolve("Configuration.xml"))); //$NON-NLS-1$
            assertEquals(1, attempt.api.calls);
        }
    }

    @Test
    public void testPartialExternalObjectExportIsRefusedNamingTheMissingRoot() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.EXTERNAL_PROCESSOR))
        {
            attempt.externalObjects = true;
            attempt.rootAnswers = List.of(List.of("ExternalDataProcessors/Probe.xml", "ExternalReports/Sales.xml")); //$NON-NLS-1$ //$NON-NLS-2$
            String answer = attempt.execute();
            String message = JsonParser.parseString(answer).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
            assertTrue(message, message.contains("only partly: 1 of 2 root files are missing (ExternalReports/Sales.xml)")); //$NON-NLS-1$
            assertFalse(message, message.contains("ExternalDataProcessors/Probe.xml")); //$NON-NLS-1$
            assertTrue(message, message.contains(McpConstants.EXPORT_NOT_PUBLISHED));
            assertEquals(1, attempt.api.calls);
            assertEquals(List.of(), List.of(attempt.output.toFile().list()));
        }
    }

    @Test
    public void testEmptyExternalObjectExportIsRefusedAfterRetry() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.NOTHING))
        {
            attempt.externalObjects = true;
            attempt.rootAnswers = List.of(List.of("ExternalDataProcessors/Probe.xml")); //$NON-NLS-1$
            String message = JsonParser.parseString(attempt.execute()).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
            assertTrue(message, message.contains("EDT returned without writing root files ExternalDataProcessors/Probe.xml")); //$NON-NLS-1$
            assertEquals(2, attempt.api.calls);
            assertEquals(List.of(), List.of(attempt.output.toFile().list()));
        }
    }

    @Test
    public void testExternalObjectsProjectWithoutObjectsIsRefusedBeforeNativeCall() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.NOTHING))
        {
            attempt.externalObjects = true;
            attempt.rootAnswers = List.of(List.of());
            String message = JsonParser.parseString(attempt.execute()).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
            assertTrue(message, message.contains("holds no external data processors or reports")); //$NON-NLS-1$
            assertTrue(message, message.contains("create_metadata")); //$NON-NLS-1$
            assertTrue(message, message.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
            assertEquals(0, attempt.api.calls);
            assertEquals(List.of(), List.of(attempt.output.toFile().list()));
        }
    }

    @Test
    public void testUnreadableExternalRootsAreRefusedBeforeNativeCall() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.EXTERNAL_PROCESSOR))
        {
            attempt.externalObjects = true;
            attempt.rootFailure = new IllegalStateException("Could not read the external data processors"); //$NON-NLS-1$
            String message = JsonParser.parseString(attempt.execute()).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
            assertTrue(message, message.startsWith("Could not read the external data processors")); //$NON-NLS-1$
            assertTrue(message, message.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
            assertEquals(0, attempt.api.calls);
        }
    }

    @Test
    public void testUnstartedExternalObjectsProjectReadsItsRootsAfterHandoff() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.EXTERNAL_PROCESSOR))
        {
            List<List<String>> answers = new ArrayList<>();
            answers.add(null);
            answers.add(List.of("ExternalDataProcessors/Probe.xml")); //$NON-NLS-1$
            attempt.externalObjects = true;
            attempt.rootAnswers = answers;
            String answer = attempt.execute();
            assertTrue(answer, answer.contains("status: success")); //$NON-NLS-1$
            assertEquals(2, attempt.rootReads);
            assertEquals(1, attempt.api.calls);
        }
    }

    @Test
    public void testExternalObjectsProjectStillUnstartedAfterHandoffIsNotPublished() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.EXTERNAL_PROCESSOR))
        {
            List<List<String>> answers = new ArrayList<>();
            answers.add(null);
            attempt.externalObjects = true;
            attempt.rootAnswers = answers;
            String message = JsonParser.parseString(attempt.execute()).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
            assertTrue(message, message.contains("EDT has not started")); //$NON-NLS-1$
            assertTrue(message, message.contains(McpConstants.EXPORT_NOT_PUBLISHED));
            assertEquals(1, attempt.api.calls);
            assertEquals(List.of(), List.of(attempt.output.toFile().list()));
        }
    }

    @Test
    public void testConfigurationExportKeepsConfigurationXmlContract() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.EXTERNAL_PROCESSOR))
        {
            String message = JsonParser.parseString(attempt.execute()).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
            assertTrue(message, message.contains("Configuration.xml")); //$NON-NLS-1$
            assertEquals(0, attempt.rootReads);
            assertEquals(2, attempt.api.calls);
        }
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.ROOT_FILE))
        {
            String answer = attempt.execute();
            assertTrue(answer, answer.contains("# Configuration exported to XML files")); //$NON-NLS-1$
            assertFalse(answer, answer.contains("Root files")); //$NON-NLS-1$
            assertEquals(0, attempt.rootReads);
        }
    }

    @Test
    public void testExternalObjectExportRefusesExistingContentBeforeNativeCall() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.EXTERNAL_PROCESSOR))
        {
            attempt.externalObjects = true;
            Path old = attempt.output.resolve("Configuration.xml"); //$NON-NLS-1$
            Files.writeString(old, "old"); //$NON-NLS-1$
            String answer = attempt.execute();
            assertTrue(answer, answer.contains("new or empty outputPath")); //$NON-NLS-1$
            assertEquals(0, attempt.api.calls);
            assertEquals("old", Files.readString(old)); //$NON-NLS-1$
        }
    }

    @Test
    public void testExternalObjectExportDoesNotReplaceDestinationPopulatedDuringNativeCall() throws Exception
    {
        try (ExportAttempt attempt = new ExportAttempt(ExportMode.NOTHING, ExportMode.EXTERNAL_PROCESSOR))
        {
            attempt.externalObjects = true;
            Path newFile = attempt.output.resolve("Configuration.xml"); //$NON-NLS-1$
            attempt.onSettle = () -> {
                try
                {
                    Files.writeString(newFile, "not an export"); //$NON-NLS-1$
                }
                catch (IOException failure)
                {
                    throw new java.io.UncheckedIOException(failure);
                }
            };
            String answer = attempt.execute();
            assertTrue(answer, answer.contains(McpConstants.EXPORT_NOT_PUBLISHED)); //$NON-NLS-1$
            assertEquals("not an export", Files.readString(newFile)); //$NON-NLS-1$
        }
    }

    private enum ExportMode
    {
        NOTHING, CHILD_XML, ROOT_DIRECTORY, NESTED_ROOT, ROOT_FILE, EXTERNAL_PROCESSOR, EXTERNAL_REPORT,
        NESTED_EXTERNAL_XML, CONFIGURATION_METADATA_XML, EXTERNAL_BOTH
    }

    /** A normally returning CLI boundary with real output files, including its silent no-op case. */
    public static final class ExportApiProbe
    {
        private final ExportMode[] modes;
        int calls;
        Path lastOutput;
        final List<Path> outputs = new ArrayList<>();
        List<String> events = new ArrayList<>();

        /** The n-th call behaves as the n-th mode; calls beyond the list repeat the last one. */
        ExportApiProbe(ExportMode... modes)
        {
            this.modes = modes;
        }

        public void exportProject(String projectName, Path output) throws IOException
        {
            ExportMode mode = modes[Math.min(calls, modes.length - 1)];
            calls++;
            lastOutput = output;
            outputs.add(output);
            events.add("export");
            switch (mode)
            {
            case CHILD_XML:
                Files.writeString(output.resolve("Catalog.xml"), "<Metadata/>");
                break;
            case ROOT_DIRECTORY:
                Files.createDirectories(output.resolve("Configuration.xml")); // idempotent: the retry calls again
                break;
            case NESTED_ROOT:
                Files.createDirectories(output.resolve("elsewhere"));
                Files.writeString(output.resolve("elsewhere/Configuration.xml"), "<Metadata/>");
                break;
            case ROOT_FILE:
                Files.writeString(output.resolve("Configuration.xml"), "<Metadata/>");
                break;
            case CONFIGURATION_METADATA_XML:
                Files.writeString(Files.createDirectories(output.resolve("DataProcessors")).resolve("Probe.xml"), //$NON-NLS-1$ //$NON-NLS-2$
                    "<Metadata/>"); //$NON-NLS-1$
                Files.writeString(Files.createDirectories(output.resolve("Reports")).resolve("Probe.xml"), //$NON-NLS-1$ //$NON-NLS-2$
                    "<Metadata/>"); //$NON-NLS-1$
                break;
            case EXTERNAL_BOTH:
                Files.writeString(Files.createDirectories(output.resolve("ExternalDataProcessors")).resolve("Probe.xml"), //$NON-NLS-1$ //$NON-NLS-2$
                    "<Metadata/>"); //$NON-NLS-1$
                Files.writeString(Files.createDirectories(output.resolve("ExternalReports")).resolve("Probe.xml"), //$NON-NLS-1$ //$NON-NLS-2$
                    "<Metadata/>"); //$NON-NLS-1$
                break;
            case EXTERNAL_PROCESSOR, EXTERNAL_REPORT, NESTED_EXTERNAL_XML:
                String folder = switch (mode)
                {
                case EXTERNAL_PROCESSOR -> "ExternalDataProcessors"; //$NON-NLS-1$
                case EXTERNAL_REPORT -> "ExternalReports"; //$NON-NLS-1$
                default -> "ExternalReports/Probe"; //$NON-NLS-1$
                };
                Path directory = Files.createDirectories(output.resolve(folder));
                Files.writeString(directory.resolve("Probe.xml"), "<Metadata/>"); //$NON-NLS-1$ //$NON-NLS-2$
                break;
            default:
                break;
            }
        }
    }

    private static final class ExportAttempt implements AutoCloseable
    {
        final IProject project;
        final Path output;
        final ExportApiProbe api;
        final BackgroundJobs jobs = new BackgroundJobs(20, 1);
        final BackgroundJobAdmission admission = new BackgroundJobAdmission(jobs,
            ExportConfigurationToXmlTool.NAME, "accepted"); //$NON-NLS-1$
        final List<String> events = new ArrayList<>();
        List<String> notReady = List.of();
        Runnable onSettle = () -> { };
        boolean pauseCompletes = true;
        boolean externalObjects;
        boolean useRealProjectClassification;
        /** Successive answers of the model's external roots; the last one repeats. Null entry = not started. */
        List<List<String>> rootAnswers;
        RuntimeException rootFailure;
        int rootReads;

        ExportAttempt(ExportMode... modes) throws Exception
        {
            project = mock(IProject.class);
            when(project.getName()).thenReturn("ExportRootProbe"); //$NON-NLS-1$
            output = Files.createTempDirectory("export-root-probe-");
            api = new ExportApiProbe(modes);
            api.events = events;
            rootAnswers = List.of(List.of(modes[0] == ExportMode.EXTERNAL_REPORT
                ? "ExternalReports/Probe.xml" : "ExternalDataProcessors/Probe.xml")); //$NON-NLS-1$ //$NON-NLS-2$

        }

        String execute()
        {
            ExportConfigurationToXmlTool tool = new ExportConfigurationToXmlTool(admission,
                new ExportSupport(name -> project)
                {
                    @Override
                    protected boolean requireProject(String name)
                    {
                        return useRealProjectClassification ? super.requireProject(name) : externalObjects;
                    }

                    @Override
                    protected List<String> externalRoots(String name)
                    {
                        rootReads++;
                        if (rootFailure != null)
                        {
                            throw rootFailure;
                        }
                        return rootAnswers.get(Math.min(rootReads, rootAnswers.size()) - 1);
                    }

                    @Override
                    protected Object exportApi() { return api; }

                    @Override
                    protected boolean outsideWorkspace(Path path) { return false; }

                    @Override
                    protected Path protectedOverlap(Path path) { return WorkspacePaths.protectedOverlap(path, List.of(), null); }
                }, (name, budgetMs) -> {
                events.add("settle:" + budgetMs);
                onSettle.run();
                return notReady;
            }, ms -> {
                events.add("pause:" + ms);
                if (!pauseCompletes)
                {
                    Thread.currentThread().interrupt();
                }
                return pauseCompletes;
            });
            return tool.execute(Map.of("projectName", project.getName(), "outputPath", AllowedRootsFixture.rooted(output)));
        }

        @Override
        public void close() throws Exception
        {
            jobs.close();
            assertTrue("Remove only the scratch export", BinaryToXmlConverter.deleteQuietly(output)); //$NON-NLS-1$

        }
    }

    @Test
    public void testName()
    {
        assertEquals("export_configuration_to_xml", new ExportConfigurationToXmlTool().getName()); //$NON-NLS-1$
    }

    @Test
    public void testResponseType()
    {
        // export_configuration_to_xml is an action tool with no round-trip ID and
        // no machine-structured payload, so it returns MARKDOWN (see the
        // "Response format policy" in edt-mcp-tool-conventions).
        assertEquals(ResponseType.MARKDOWN, new ExportConfigurationToXmlTool().getResponseType());
    }

    @Test
    public void testDescriptionNotEmpty()
    {
        String desc = new ExportConfigurationToXmlTool().getDescription();
        assertNotNull(desc);
        assertFalse(desc.isEmpty());
    }

    @Test
    public void testInputSchemaContainsBothParameters()
    {
        String schema = new ExportConfigurationToXmlTool().getInputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("\"projectName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"outputPath\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"waitSeconds\"")); //$NON-NLS-1$
    }

    @Test
    public void testDestinationOverwriteWarningSurvivesWireCompaction()
    {
        var schema = JsonParser.parseString(new ExportConfigurationToXmlTool().getInputSchema());
        var compacted = InputSchemaCompactor.compact(ExportConfigurationToXmlTool.NAME, schema).getAsJsonObject();
        String warning = compacted.getAsJsonObject("properties").getAsJsonObject("outputPath") //$NON-NLS-1$ //$NON-NLS-2$
            .get("description").getAsString(); //$NON-NLS-1$
        assertTrue(warning, warning.contains("replaces its entire contents")); //$NON-NLS-1$
        assertTrue(warning, warning.contains("previous XML export")); //$NON-NLS-1$
    }

    @Test
    public void testBothParamsRequired()
    {
        String schema = new ExportConfigurationToXmlTool().getInputSchema();
        int requiredIdx = schema.indexOf("\"required\""); //$NON-NLS-1$
        assertTrue("schema must declare required array", requiredIdx >= 0); //$NON-NLS-1$
        String tail = schema.substring(requiredIdx);
        assertTrue("projectName must be required", tail.contains("\"projectName\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("outputPath must be required", tail.contains("\"outputPath\"")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testGuideNotEmpty()
    {
        String guide = new ExportConfigurationToXmlTool().getGuide();
        assertNotNull(guide);
        assertFalse(guide.isEmpty());
    }

    // ==================== Argument & path validation (returns before any EDT access) ===========

    @Test
    public void testExecuteMissingProjectNameIsError()
    {
        Map<String, String> params = new HashMap<>();
        params.put("outputPath", "C:/tmp/out"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new ExportConfigurationToXmlTool().execute(params);
        assertTrue("missing projectName must produce 'projectName is required'", //$NON-NLS-1$
            result.contains("projectName is required")); //$NON-NLS-1$
    }

    @Test
    public void testExecuteMissingOutputPathIsError()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyConfig"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new ExportConfigurationToXmlTool().execute(params);
        assertTrue("missing outputPath must produce 'outputPath is required'", //$NON-NLS-1$
            result.contains("outputPath is required. Pass '<root>/<relative path>'")); //$NON-NLS-1$
    }

    @Test
    public void testExecuteOutputPathIsAFileIsError() throws IOException
    {
        // The "exists but is not a directory" guard runs purely on java.nio.file,
        // before any EDT CLI lookup — so it is reachable headless.
        Path tempFile = Files.createTempFile("export-cfg-not-a-dir", ".tmp"); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            Map<String, String> params = new HashMap<>();
            params.put("projectName", "MyConfig"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("outputPath", AllowedRootsFixture.rooted(tempFile)); //$NON-NLS-1$
            String result = new ExportConfigurationToXmlTool().execute(params);
            assertTrue("a file outputPath must be rejected as not a directory", //$NON-NLS-1$
                result.contains("is not a directory")); //$NON-NLS-1$
            assertTrue("error payload must be JSON", result.trim().startsWith("{")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            Files.deleteIfExists(tempFile);
        }
    }

    @Test
    public void testExecuteUnknownProjectIsNamedErrorAndCreatesNoDirectory() throws IOException
    {
        // #683: an unknown project is refused before the CLI API (which would throw a
        // CliApiException logged at ERROR) and before outputPath is created.
        Path parent = Files.createTempDirectory("export-cfg-unknown-project"); //$NON-NLS-1$
        Path outputPath = parent.resolve("out"); //$NON-NLS-1$
        try
        {
            String badProject = "NoSuchProject_" + System.nanoTime(); //$NON-NLS-1$
            Map<String, String> params = new HashMap<>();
            params.put("projectName", badProject); //$NON-NLS-1$
            params.put("outputPath", AllowedRootsFixture.rooted(outputPath)); //$NON-NLS-1$
            String result = new ExportConfigurationToXmlTool().execute(params);
            assertTrue("an unknown project must be a 'Project not found' error: " + result, //$NON-NLS-1$
                result.contains("Project not found")); //$NON-NLS-1$
            assertTrue("the error must name the bad project", result.contains(badProject)); //$NON-NLS-1$
            assertTrue("the error must point at list_projects", result.contains("list_projects")); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse("the error must not come from the CLI API", result.contains("Export failed")); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse("a refused export must not create outputPath", Files.exists(outputPath)); //$NON-NLS-1$
        }
        finally
        {
            Files.deleteIfExists(outputPath);
            Files.deleteIfExists(parent);
        }
    }
}
