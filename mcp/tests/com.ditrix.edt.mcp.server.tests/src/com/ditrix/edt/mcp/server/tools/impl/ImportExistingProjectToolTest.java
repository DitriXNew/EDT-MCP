/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Status;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.AllowedRootsFixture;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationOutcome;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import org.junit.rules.TemporaryFolder;

import com._1c.g5.v8.dt.core.lifecycle.WorkspaceProjectStartRequest;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.tools.impl.ImportConfigurationFromXmlTool.IImportLifecycle;
import com.ditrix.edt.mcp.server.tools.impl.ImportExistingProjectTool.IProjectRegistrar;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.ExistingProjectFolder;
import com.ditrix.edt.mcp.server.utils.ProjectImportValidation;
import com.ditrix.edt.mcp.server.utils.WorkspaceProjectImport;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests for {@link ImportExistingProjectTool}.
 * <p>
 * Project folders are written under a {@link TemporaryFolder}; the workspace is the real one the
 * test runtime provides. Creating and starting the project is injected, so every refusal, the
 * order of the checks and both answer states run headless; the real import is covered by the e2e
 * suite.
 */
public class ImportExistingProjectToolTest
{
    @org.junit.ClassRule
    public static final AllowedRootsFixture ALLOWED_ROOTS = new AllowedRootsFixture();

    private static final String EXTENSION_NATURE = ProjectImportValidation.NATURE_EXTENSION;
    private static final String EXTERNAL_NATURE = ProjectImportValidation.NATURE_EXTERNAL_OBJECTS;

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private final List<IProject> projects = new ArrayList<>();
    private final CountingRegistrar registrar = new CountingRegistrar();

    @After
    public void deleteProjects() throws CoreException
    {
        for (IProject project : projects)
        {
            if (project.exists())
            {
                project.delete(false, true, new NullProgressMonitor());
            }
        }
    }

    // ---- contract ----

    @Test
    public void testNameResponseTypeAndDescription()
    {
        ImportExistingProjectTool tool = new ImportExistingProjectTool();
        assertEquals("import_existing_project", tool.getName());
        assertEquals(ResponseType.MARKDOWN, tool.getResponseType());
        assertTrue(tool.getDescription().contains("get_tool_guide('import_existing_project')"));
        assertNull("a MARKDOWN tool declares no output schema", tool.getOutputSchema());
    }

    @Test
    public void testSchemaHoldsTheRequiredPathAndTheWait()
    {
        JsonObject schema = JsonParser.parseString(new ImportExistingProjectTool().getInputSchema())
            .getAsJsonObject();
        assertEquals(2, schema.getAsJsonObject("properties").size());
        assertTrue(schema.getAsJsonObject("properties").has("path"));
        JsonObject wait = schema.getAsJsonObject("properties").getAsJsonObject("waitSeconds");
        assertEquals(0, wait.get("minimum").getAsInt());
        assertEquals(45, wait.get("maximum").getAsInt());
        assertEquals("path", schema.getAsJsonArray("required").get(0).getAsString());
        assertEquals(1, schema.getAsJsonArray("required").size());
        assertTrue(new ImportExistingProjectTool().getDescription().contains("jobId"));
    }

    @Test
    public void testGuideIsBundled()
    {
        String guide = new ImportExistingProjectTool().getGuide();
        assertTrue(guide.contains("does not rename") || guide.contains("no way to rename"));
        assertTrue(guide.contains("deleteContent=false"));
    }

    // ---- refusals before the workspace is looked at ----

    @Test
    public void testMissingPathArgument()
    {
        assertRefused(run(new HashMap<>()), "path");
    }

    @Test
    public void testRelativePath()
    {
        assertRefused(run("some/relative/folder"), "does not start with a configured root name");
    }

    @Test
    public void testPathThatDoesNotExist()
    {
        assertRefused(run(temporary.getRoot().toPath().resolve("missing").toString()), "does not exist");
    }

    @Test
    public void testPathThatIsAFile() throws Exception
    {
        Path file = temporary.newFile("plain.txt").toPath();
        assertRefused(run(file.toString()), "not a directory");
    }

    @Test
    public void testFolderWithoutDescriptor() throws Exception
    {
        assertRefused(run(temporary.newFolder("empty").toString()), "No .project", "contains .project");
    }

    @Test
    public void testFolderWithoutManifest() throws Exception
    {
        Path folder = project("NoManifest", EXTENSION_NATURE, null);
        Files.delete(folder.resolve("DT-INF/PROJECT.PMF"));
        assertRefused(run(folder.toString()), "PROJECT.PMF");
    }

    @Test
    public void testIncompleteManifest() throws Exception
    {
        Path folder = project("Incomplete", EXTENSION_NATURE, null);
        Files.writeString(folder.resolve("DT-INF/PROJECT.PMF"), "Manifest-Version: 1.0\n", StandardCharsets.UTF_8);
        assertRefused(run(folder.toString()), "unreadable or incomplete");
    }

    @Test
    public void testDescriptorThatIsNotXml() throws Exception
    {
        Path folder = project("Broken", EXTENSION_NATURE, null);
        Files.writeString(folder.resolve(".project"), "<projectDescription><name>", StandardCharsets.UTF_8);
        assertRefused(run(folder.toString()), "cannot be read as XML");
    }

    @Test
    public void testDescriptorWithoutAName() throws Exception
    {
        Path folder = project("Nameless", EXTENSION_NATURE, null);
        Files.writeString(folder.resolve(".project"),
            "<projectDescription><name> </name><natures><nature>" + EXTENSION_NATURE
                + "</nature></natures></projectDescription>", StandardCharsets.UTF_8);
        assertRefused(run(folder.toString()), "no <name>");
    }

    @Test
    public void testPlainEclipseProjectIsNotAnEdtProject() throws Exception
    {
        Path folder = project("Plain", "org.eclipse.jdt.core.javanature", null);
        assertRefused(run(folder.toString()), "none of the", "org.eclipse.jdt.core.javanature");
    }

    @Test
    public void testIllegalProjectName() throws Exception
    {
        Path folder = project("bad/name", EXTENSION_NATURE, null);
        assertRefused(run(folder.toString()), "bad/name", "<name>");
    }

    // ---- refusals that depend on the workspace ----

    @Test
    public void testTakenNameIsRefusedAndRenamingIsNotOffered() throws Exception
    {
        String name = unique();
        IProject existing = createWorkspaceProject(name);
        Path folder = project(name, EXTERNAL_NATURE, null);
        String message = assertRefused(run(folder.toString()), name, "already exists", "does not rename");
        assertTrue(message, message.contains("in another folder"));
        com.ditrix.edt.mcp.server.utils.LocationLeakAssert.assertNoProjectLocation(message, existing);
    }

    @Test
    public void testFolderAlreadyImportedUnderTheSameNameSaysSo() throws Exception
    {
        String name = unique();
        Path folder = project(name, EXTERNAL_NATURE, null);
        createWorkspaceProjectAt(name, folder).open(new NullProgressMonitor());
        assertRefused(run(folder.toString()), "already imported", name);
    }

    @Test
    public void testFailingLifecycleServiceStillGivesTheAlreadyImportedRefusal() throws Exception
    {
        String name = unique();
        Path folder = project(name, EXTERNAL_NATURE, null);
        createWorkspaceProjectAt(name, folder).open(new NullProgressMonitor());
        FakeLifecycle lifecycle = new FakeLifecycle(true);
        lifecycle.failing = true;

        String result = ImportExistingProjectTool.executeWith(params(folder.toString()), registrar, lifecycle, 50L);

        assertRefused(result, "already imported", name, "state unknown");
        assertTrue("nothing is registered", registrar.folders.isEmpty());
    }

    @Test
    public void testClosedProjectOfTheSameFolderIsJustOpened() throws Exception
    {
        String name = unique();
        Path folder = project(name, EXTERNAL_NATURE, null);
        createWorkspaceProjectAt(name, folder);

        String answer = run(folder.toString(), true);

        assertEquals("the registrar opens it", List.of(folder), registrar.folders);
        assertTrue(answer, answer.contains("state: ready"));
        assertTrue(answer, answer.contains("was already in the workspace, closed"));
        assertNull(ImportConfigurationFromXmlTool.importClaimedAt(name));
    }

    @Test
    public void testFolderInsideAnotherWorkspaceProjectIsRefused() throws Exception
    {
        String outer = unique();
        Path outerFolder = temporary.newFolder().toPath().resolve(outer);
        Files.createDirectories(outerFolder);
        createWorkspaceProjectAt(outer, outerFolder);
        String name = unique();
        Path inner = project(name, EXTERNAL_NATURE, null);
        Path nested = outerFolder.resolve(name);
        Files.move(inner, nested);
        assertRefused(run(nested.toString()), "inside the folder", "'" + outer + "'");
        assertTrue(registrar.folders.isEmpty());
    }

    @Test
    public void testFolderHoldingAnotherWorkspaceProjectIsRefused() throws Exception
    {
        String name = unique();
        Path folder = project(name, EXTERNAL_NATURE, null);
        String inner = unique();
        Path innerFolder = folder.resolve("sub").resolve(inner);
        Files.createDirectories(innerFolder);
        createWorkspaceProjectAt(inner, innerFolder);
        assertRefused(run(folder.toString()), "contains the folder of the workspace project '" + inner + "'");
        assertTrue(registrar.folders.isEmpty());
    }

    @Test
    public void testFolderDirectlyInTheWorkspaceUnderAnotherNameIsRefused() throws Exception
    {
        // Only the check is exercised: nothing is written into the workspace folder.
        org.eclipse.core.runtime.IPath workspace = ResourcesPlugin.getWorkspace().getRoot().getLocation();
        String problem = com.ditrix.edt.mcp.server.utils.WorkspaceProjectImport.locationProblem(
            ResourcesPlugin.getWorkspace(), unique(), workspace.append(unique()));
        assertNotNull(problem);
    }

    @Test
    public void testStartedInTheLastInstantIsReportedAsReady() throws Exception
    {
        String name = unique();
        Path folder = project(name, EXTERNAL_NATURE, null);
        // A zero budget skips the wait loop: only the final readiness check can say "ready".
        String answer = ImportExistingProjectTool.executeWith(params(folder.toString()), registrar,
            new FakeLifecycle(true), 0L);
        assertTrue(answer, answer.contains("state: ready"));
        assertTrue(answer, answer.contains("projectReady: true"));
    }

    @Test
    public void testFolderThatIsAnotherWorkspaceProjectIsRefused() throws Exception
    {
        String name = unique();
        String other = unique();
        Path folder = project(name, EXTERNAL_NATURE, null);
        createWorkspaceProjectAt(other, folder);
        assertRefused(run(folder.toString()), "already the workspace project '" + other + "'", name);
    }

    @Test
    public void testExtensionWithAMissingBaseNamesTheBase() throws Exception
    {
        String base = unique();
        Path folder = project(unique(), EXTENSION_NATURE, base);
        assertRefused(run(folder.toString()), "Import the base project '" + base + "' first");
    }

    @Test
    public void testBaseThatIsNotAConfigurationIsRefused() throws Exception
    {
        String base = unique();
        IProject project = createWorkspaceProject(base);
        project.open(new NullProgressMonitor());
        Path folder = project(unique(), EXTENSION_NATURE, base);
        assertRefused(run(folder.toString()), base, "not a configuration project");
    }

    @Test
    public void testExtensionWithoutBaseIsRefused() throws Exception
    {
        Path folder = project(unique(), EXTENSION_NATURE, null);
        assertRefused(run(folder.toString()), "declares no Base-Project", "extension");
        assertTrue(registrar.folders.isEmpty());
    }

    @Test
    public void testConfigurationWithABaseIsRefusedEvenWhenTheBaseIsOpen() throws Exception
    {
        String base = unique();
        createWorkspaceProject(base).open(new NullProgressMonitor());
        Path folder = project(unique(), ProjectImportValidation.NATURE_CONFIGURATION, base, "8.3.27");
        assertRefused(run(folder.toString()), "configuration", "depends on no other project");
        assertTrue(registrar.folders.isEmpty());
    }

    @Test
    public void testMalformedRuntimeVersionIsRefusedBeforeRegistration() throws Exception
    {
        for (String runtime : new String[] { "8.3", "8.3.27.bad", "8.3.27.", "8.3.27.1.2", "x.y.z" })
        {
            Path folder = project(unique(), ProjectImportValidation.NATURE_CONFIGURATION, null, runtime);
            assertRefused(run(folder.toString()), "invalid Runtime-Version '" + runtime + "'");
        }
        assertTrue("a refusal must never create anything", registrar.folders.isEmpty());
    }

    @Test
    public void testMalformedRuntimeVersionOfExternalObjectsWithoutBaseIsRefusedBeforeRegistration() throws Exception
    {
        Path folder = project(unique(), ProjectImportValidation.NATURE_EXTERNAL_OBJECTS, null, "8.3");
        assertRefused(run(folder.toString()), "invalid Runtime-Version '8.3'");
        assertTrue("a refusal must never create anything", registrar.folders.isEmpty());
    }

    @Test
    public void testConfigurationWithANumericBuildSuffixPassesTheRuntimeSyntax() throws Exception
    {
        Path folder = project(unique(), ProjectImportValidation.NATURE_CONFIGURATION, null, "8.5.1.1234");
        String answer = run(folder.toString(), true);
        assertEquals(List.of(folder), registrar.folders);
        assertTrue(answer, answer.contains("kind: configuration"));
    }

    @Test
    public void testReadinessCheckFailureAfterRegistrationIsMarkedAsMutated() throws Exception
    {
        String name = unique();
        Path folder = project(name, EXTERNAL_NATURE, null);
        FakeLifecycle lifecycle = new FakeLifecycle(true);
        lifecycle.failing = true;

        String answer = ImportExistingProjectTool.executeWith(params(folder.toString()), registrar, lifecycle, 0L);

        JsonObject json = JsonParser.parseString(answer).getAsJsonObject();
        assertFalse(answer, json.get("success").getAsBoolean());
        assertTrue(answer, json.get("error").getAsString().contains("is registered"));
        assertTrue(answer, answer.contains("mutationCommitted"));
        assertEquals(1, registrar.folders.size());
        assertNull(ImportConfigurationFromXmlTool.importClaimedAt(name));
    }

    @Test
    public void testRunningImportOfTheSameNameIsRefused() throws Exception
    {
        String name = unique();
        Path folder = project(name, EXTERNAL_NATURE, null);
        assertNull(ImportConfigurationFromXmlTool.tryClaimImport(name));
        try
        {
            assertRefused(run(folder.toString()), "already in progress");
        }
        finally
        {
            ImportConfigurationFromXmlTool.releaseImport(name);
        }
    }

    // ---- the happy path and its states ----

    @Test
    public void testExtensionWithAnOpenBaseIsRegisteredAndReported() throws Exception
    {
        String base = unique();
        IProject baseProject = createWorkspaceProject(base);
        baseProject.open(new NullProgressMonitor());
        IProjectDescription description = baseProject.getDescription();
        description.setNatureIds(new String[] { ProjectImportValidation.NATURE_CONFIGURATION });
        baseProject.setDescription(description, IResource.AVOID_NATURE_CONFIG, new NullProgressMonitor());
        String name = unique();
        Path folder = project(name, EXTENSION_NATURE, base);

        String answer = run(folder.toString(), true);

        assertEquals("the project is registered once, at the folder", List.of(folder), registrar.folders);
        assertTrue(answer, answer.contains("project: " + name));
        assertTrue(answer, answer.contains("kind: extension"));
        assertTrue(answer, answer.contains("baseProject: " + base));
        assertTrue(answer, answer.contains("state: ready"));
        assertTrue(answer, answer.contains("projectReady: true"));
        assertTrue("the body names the folder by its root address", answer.contains(AllowedRootsFixture.rooted(folder)));
        assertTrue("a folder outside the workspace is flagged", answer.contains("outsideWorkspace: true"));
        assertNull("the claim is released", ImportConfigurationFromXmlTool.importClaimedAt(name));
    }

    @Test
    public void testProjectEdtHasNotStartedYetIsReportedAsImporting() throws Exception
    {
        String name = unique();
        Path folder = project(name, EXTERNAL_NATURE, null);

        String answer = run(folder.toString(), false);

        assertEquals(1, registrar.folders.size());
        assertTrue(answer, answer.contains("state: importing"));
        assertTrue(answer, answer.contains("projectReady: false"));
        assertTrue(answer, answer.contains("startWaitSeconds:"));
        assertTrue(answer, answer.contains("kind: external objects"));
        assertFalse("no base was declared", answer.contains("baseProject"));
        assertNull(ImportConfigurationFromXmlTool.importClaimedAt(name));
    }

    @Test
    public void testPlatformFailureIsAnErrorWithAnUnknownOutcomeAndReleasesTheClaim() throws Exception
    {
        String name = unique();
        Path folder = project(name, EXTERNAL_NATURE, null);
        registrar.failure = new CoreException(Status.error("disk full"));

        String answer = ImportExistingProjectTool.executeWith(params(folder.toString()), registrar,
            new FakeLifecycle(true), 50L);

        JsonObject json = JsonParser.parseString(answer).getAsJsonObject();
        assertFalse(answer, json.get("success").getAsBoolean());
        assertTrue(answer, json.get("error").getAsString().contains("disk full"));
        assertTrue(answer, answer.contains("mutationOutcomeUnknown"));
        assertNull(ImportConfigurationFromXmlTool.importClaimedAt(name));
    }

    @Test
    public void testABusyWorkspaceRootAnswersTheGateRefusalAndReleasesTheClaim() throws Exception
    {
        String name = unique();
        Path folder = project(name, EXTERNAL_NATURE, null);
        String refusal = ToolResult.error("EDT did not start import_existing_project: busy. " //$NON-NLS-1$
            + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).put("reason", "workspaceBusy").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        registrar.failure = new WorkspaceProjectImport.WorkspaceBusyException("busy", refusal); //$NON-NLS-1$

        String answer = ImportExistingProjectTool.executeWith(params(folder.toString()), registrar,
            new FakeLifecycle(true), 50L);

        assertEquals(refusal, answer);
        assertNull(ImportConfigurationFromXmlTool.importClaimedAt(name));
    }

    @Test
    public void testFailedReopenOfAClosedProjectIsPlainErrorWithoutMutationMarker() throws Exception
    {
        String name = unique();
        Path folder = project(name, EXTERNAL_NATURE, null);
        createWorkspaceProjectAt(name, folder);
        registrar.failure = new CoreException(Status.error("cannot open"));

        String answer = ImportExistingProjectTool.executeWith(params(folder.toString()), registrar,
            new FakeLifecycle(true), 50L);

        assertRefused(answer, "cannot open", "still closed");
        assertNull(ImportConfigurationFromXmlTool.importClaimedAt(name));
    }

    @Test
    public void testNoRefusalReachesTheRegistrar() throws Exception
    {
        run("relative");
        run(temporary.newFolder("nothing").toString());
        String name = unique();
        createWorkspaceProject(name);
        run(project(name, EXTERNAL_NATURE, null).toString());
        assertTrue("a refusal must never create anything", registrar.folders.isEmpty());
    }

    // ---- job mode (#1080) ----

    @Test
    public void testInvalidWaitSecondsIsRefusedBeforeAnything() throws Exception
    {
        Path folder = project(unique(), EXTERNAL_NATURE, null);
        for (String bad : new String[] { "-1", "46", "1.5", "x" })
        {
            Map<String, String> params = params(folder.toString());
            params.put("waitSeconds", bad);
            String message = assertRefused(run(params), "waitSeconds", "0 to 45");
            assertTrue(message, message.contains(bad));
        }
        assertTrue("nothing is registered", registrar.folders.isEmpty());
    }

    @Test
    public void testAnUnfinishedStartIsHandedOverAsAJobThatSaysTheProjectIsRegisteredAndEndsReady()
        throws Exception
    {
        String name = unique();
        Path folder = project(name, EXTERNAL_NATURE, null);
        FakeLifecycle lifecycle = new FakeLifecycle(false);
        try (BackgroundJobs jobs = new BackgroundJobs(10, 4))
        {
            String pending = ImportExistingProjectTool.executeWith(params(folder.toString()), registrar, lifecycle,
                30_000L, jobs, afterRegistration(lifecycle));

            assertTrue(pending, pending.contains("status: running"));
            assertTrue(pending, pending.contains("projectRegistered: true"));
            assertTrue(pending, pending.contains("IS registered") && pending.contains("list_projects"));
            assertTrue(pending, pending.contains("get_job_status"));
            String jobId = frontMatter(pending, "jobId");
            assertEquals("registered once", List.of(folder), registrar.folders);

            lifecycle.started = true;
            JobSnapshot done = jobs.await(jobId, 5_000L);
            assertEquals(BackgroundJobs.Status.DONE, done.getStatus());
            String answer = String.valueOf(done.getResult());
            assertTrue(answer, answer.contains("state: ready") && answer.contains("project: " + name));
            assertNull("the claim is released", ImportConfigurationFromXmlTool.importClaimedAt(name));
        }
    }

    @Test
    public void testCancelAfterTheRegistrationStopsOnlyTheWaitAndSaysTheProjectStaysRegistered() throws Exception
    {
        String name = unique();
        Path folder = project(name, EXTERNAL_NATURE, null);
        try (BackgroundJobs jobs = new BackgroundJobs(10, 4))
        {
            FakeLifecycle lifecycle = new FakeLifecycle(false);
            String pending = ImportExistingProjectTool.executeWith(params(folder.toString()), registrar, lifecycle,
                60_000L, jobs, afterRegistration(lifecycle));
            assertTrue(pending, pending.contains("projectRegistered: true"));
            String jobId = frontMatter(pending, "jobId");

            CancellationResult cancelled = jobs.cancel(jobId);

            assertEquals(CancellationOutcome.TERMINATED, cancelled.getOutcome());
            JobSnapshot job = jobs.await(jobId, 5_000L);
            assertEquals(BackgroundJobs.Status.CANCELLED, job.getStatus());
            String answer = String.valueOf(job.getResult());
            assertTrue(answer, answer.contains("startWaitCancelled: true"));
            assertTrue(answer, answer.contains("registration stays") && answer.contains("list_projects"));
            assertTrue("the preview says what a cancel leaves", job.getCancellationPreview().contains("stays registered"));
            assertEquals("nothing is undone or repeated", List.of(folder), registrar.folders);
            assertTrue("the claim is released once the job ends", awaitClaimReleased(name));
            assertEquals("a second cancel stops nothing", CancellationOutcome.ALREADY_TERMINAL,
                jobs.cancel(jobId).getOutcome());
        }
    }

    @Test
    public void testCancelBeforeTheRegistrationLeavesTheWorkspaceUnchanged() throws Exception
    {
        String name = unique();
        Path folder = project(name, EXTERNAL_NATURE, null);
        java.util.concurrent.CountDownLatch hold = new java.util.concurrent.CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(10, 1))
        {
            jobs.start("other", 60_000, "blocker", progress -> {
                hold.await(10, TimeUnit.SECONDS);
                return "ok";
            });
            Map<String, String> params = params(folder.toString());
            params.put("waitSeconds", "0");
            String pending = ImportExistingProjectTool.executeWith(params, registrar, new FakeLifecycle(true),
                50L, jobs);
            assertTrue(pending, pending.contains("projectRegistered: false"));
            String jobId = frontMatter(pending, "jobId");

            assertEquals(CancellationOutcome.CANCELLED, jobs.cancel(jobId).getOutcome());
            hold.countDown();

            assertEquals(BackgroundJobs.Status.CANCELLED, jobs.await(jobId, 5_000L).getStatus());
            assertTrue("a queued job never registers", registrar.folders.isEmpty());
            assertTrue(awaitClaimReleased(name));
        }
    }

    @Test
    public void testAReadinessFailureInTheJobIsACommittedFailureForThePoller() throws Exception
    {
        String name = unique();
        Path folder = project(name, EXTERNAL_NATURE, null);
        FakeLifecycle lifecycle = new FakeLifecycle(false);
        try (BackgroundJobs jobs = new BackgroundJobs(10, 4))
        {
            Map<String, String> params = params(folder.toString());
            params.put("waitSeconds", "1");
            String pending = ImportExistingProjectTool.executeWith(params, registrar, lifecycle, 60_000L, jobs);
            String jobId = frontMatter(pending, "jobId");

            lifecycle.failing = true;
            JobSnapshot failed = jobs.await(jobId, 5_000L);

            assertEquals(BackgroundJobs.Status.FAILED, failed.getStatus());
            assertEquals("the poller learns the project changed", "mutationCommitted", failed.getErrorMarker());
            assertTrue(failed.getErrorMessage(), failed.getErrorMessage().contains("is registered"));
            assertTrue(awaitClaimReleased(name));
        }
    }

    /** The call's wait, ended once the job has registered the project and polls its start: no wall-clock race. */
    /** A registered folder is a project folder: the answer still names it by its root address, not the project. */
    @Test
    public void testTheRegisteredLocationIsShownByItsRootAddress() throws Exception
    {
        String name = unique();
        Path folder = project(name, ProjectImportValidation.NATURE_CONFIGURATION, null);
        createWorkspaceProjectAt(name, folder);
        ExistingProjectFolder found = ExistingProjectFolder.inspect(folder).folder();
        String answer = com.ditrix.edt.mcp.server.utils.LocationScrubber.scrubAnswer(
            ImportExistingProjectTool.renderAnswer(found, true, 0L, true, false, false));
        String rooted = AllowedRootsFixture.rooted(folder);
        assertEquals(answer, rooted, frontMatter(answer, "location")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("- Location: " + rooted)); //$NON-NLS-1$
    }

    private static ImportExistingProjectTool.JobWait afterRegistration(FakeLifecycle lifecycle)
    {
        return (jobs, jobId, waitSeconds) -> {
            try
            {
                assertTrue("the job registers the project", lifecycle.polled.await(30, TimeUnit.SECONDS));
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
            return jobs.get(jobId);
        };
    }

    private static String frontMatter(String markdown, String key)
    {
        for (String line : markdown.split("\n"))
        {
            if (line.startsWith(key + ": "))
            {
                return line.substring(key.length() + 2).trim();
            }
        }
        throw new AssertionError("no " + key + " in:\n" + markdown);
    }

    private static boolean awaitClaimReleased(String name) throws InterruptedException
    {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (ImportConfigurationFromXmlTool.importClaimedAt(name) != null)
        {
            if (System.nanoTime() > deadline)
            {
                return false;
            }
            Thread.sleep(20);
        }
        return true;
    }

    // ---- helpers ----

    private String run(String path)
    {
        Map<String, String> params = params(path);
        return ImportExistingProjectTool.executeWith(params, registrar, new FakeLifecycle(true), 50L);
    }

    private String run(String path, boolean started)
    {
        return ImportExistingProjectTool.executeWith(params(path), registrar, new FakeLifecycle(started), 50L);
    }

    private String run(Map<String, String> params)
    {
        return ImportExistingProjectTool.executeWith(params, registrar, new FakeLifecycle(true), 50L);
    }

    private static Map<String, String> params(String path)
    {
        Map<String, String> params = new HashMap<>();
        params.put("path", path != null && java.nio.file.Path.of(path).isAbsolute() ? AllowedRootsFixture.rooted(java.nio.file.Path.of(path)) : path);
        return params;
    }

    /** Asserts an error JSON carrying no mutation marker, and returns its message. */
    private static String assertRefused(String result, String... fragments)
    {
        assertTrue("a refusal must be error JSON: " + result, result.startsWith("{"));
        JsonObject answer = JsonParser.parseString(result).getAsJsonObject();
        assertFalse(result, answer.get("success").getAsBoolean());
        String message = answer.get("error").getAsString();
        for (String fragment : fragments)
        {
            assertTrue(message, message.contains(fragment));
        }
        assertFalse(result, result.contains("mutationCommitted"));
        assertFalse(result, result.contains("mutationOutcomeUnknown"));
        return message;
    }

    private static String unique()
    {
        return "ZZImportExisting" + UUID.randomUUID().toString().replace("-", "");
    }

    /** Writes a project folder: .project with the nature, DT-INF/PROJECT.PMF, src/. */
    private Path project(String name, String nature, String base) throws Exception
    {
        return project(name, nature, base, "8.5.1");
    }

    private Path project(String name, String nature, String base, String runtime) throws Exception
    {
        File root = temporary.newFolder();
        Path folder = root.toPath().resolve(name.replace('/', '_'));
        Files.createDirectories(folder.resolve("DT-INF"));
        Files.createDirectories(folder.resolve("src"));
        Files.writeString(folder.resolve(".project"),
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?><projectDescription><name>" + name + "</name><natures>"
                + "<nature>org.eclipse.xtext.ui.shared.xtextNature</nature><nature>" + nature + "</nature>"
                + "</natures></projectDescription>", StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("DT-INF/PROJECT.PMF"),
            "Manifest-Version: 1.0\nRuntime-Version: " + runtime + "\n" + (base == null ? "" : "Base-Project: " + base + "\n"),
            StandardCharsets.UTF_8);
        return folder;
    }

    private IProject createWorkspaceProject(String name) throws CoreException
    {
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(name);
        projects.add(project);
        project.create(new NullProgressMonitor());
        return project;
    }

    /** A workspace project located at {@code folder}, left closed so no EDT context is started. */
    private IProject createWorkspaceProjectAt(String name, Path folder) throws CoreException
    {
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(name);
        projects.add(project);
        IProjectDescription description = ResourcesPlugin.getWorkspace().newProjectDescription(name);
        description.setLocation(org.eclipse.core.runtime.Path.fromOSString(folder.toString()));
        project.create(description, new NullProgressMonitor());
        return project;
    }

    private static final class CountingRegistrar implements IProjectRegistrar
    {
        final List<Path> folders = new ArrayList<>();
        CoreException failure;

        @Override
        public IProject register(ExistingProjectFolder folder) throws CoreException
        {
            if (failure != null)
            {
                throw failure;
            }
            folders.add(folder.path());
            return mock(IProject.class);
        }
    }

    private static final class FakeLifecycle implements IImportLifecycle
    {
        volatile boolean started;
        volatile boolean failing;
        /** Counted down on the first start poll, which comes after the job recorded the registration. */
        final java.util.concurrent.CountDownLatch polled = new java.util.concurrent.CountDownLatch(1);

        FakeLifecycle(boolean started)
        {
            this.started = started;
        }

        @Override
        public boolean projectExists(IProject project)
        {
            return true;
        }

        @Override
        public void refreshLocal(IProject project, IProgressMonitor monitor)
        {
            throw new AssertionError("an opened project needs no refresh from this tool");
        }

        @Override
        public void permitImport(IProject project)
        {
            throw new AssertionError("no import latch exists for an existing project");
        }

        @Override
        public boolean isStarted(IProject project)
        {
            polled.countDown();
            if (failing)
            {
                throw new IllegalStateException("service is stopping");
            }
            return started;
        }

        @Override
        public void startWorkspaceProjects(Collection<WorkspaceProjectStartRequest> requests,
            IProgressMonitor monitor)
        {
            throw new AssertionError("opening the project is what starts it; no start request is made");
        }

        @Override
        public boolean hasDtProject(IProject project)
        {
            return started;
        }
    }
}
