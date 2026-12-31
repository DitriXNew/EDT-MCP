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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceVisitor;
import org.eclipse.core.runtime.Path;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.ditrix.edt.mcp.server.execution.ActiveToolCall;
import com.ditrix.edt.mcp.server.execution.ServerAccess;
import com.ditrix.edt.mcp.server.execution.ServerRuntime;
import com.ditrix.edt.mcp.server.execution.ToolCallResponder;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;
import com.ditrix.edt.mcp.server.protocol.AgentTexts;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.SearchInCodeJobs;

/**
 * Deterministic tests of the background-job path of {@link SearchInCodeTool} (#1138): the scan is
 * made "slow" by a gate inside the mocked {@code IFile.getContents()}, never by timing.
 */
public class SearchInCodeJobTest
{
    private static final String WAIT_ERROR = "waitSeconds must be an integer from 0 to 25"; //$NON-NLS-1$

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private final List<IFile> files = new ArrayList<>();
    private final List<BackgroundJobs> registries = new ArrayList<>();
    private final CountDownLatch entered = new CountDownLatch(1);
    private volatile CountDownLatch gate = new CountDownLatch(0);
    private ProjectContext context;
    private BackgroundJobs jobs;

    @Before
    public void setUp() throws Exception
    {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        var constructor = ProjectContext.class.getDeclaredConstructor(String.class, IProject.class);
        constructor.setAccessible(true);
        context = constructor.newInstance("JobPins", project); //$NON-NLS-1$
        IFolder src = mock(IFolder.class);
        when(project.findMember("src")).thenReturn(src); //$NON-NLS-1$
        doAnswer(invocation -> {
            IResourceVisitor visitor = invocation.getArgument(0);
            for (IFile file : files)
            {
                visitor.visit(file);
            }
            return null;
        }).when(src).accept(any(IResourceVisitor.class));
        file("src/CommonModules/A/Module.bsl", "Needle one\nx\n"); //$NON-NLS-1$ //$NON-NLS-2$
        file("src/CommonModules/B/Module.bsl", "needle\n"); //$NON-NLS-1$ //$NON-NLS-2$
        jobs = registry(4);
    }

    @After
    public void tearDown()
    {
        gate.countDown();
        registries.forEach(BackgroundJobs::close);
    }

    private BackgroundJobs registry(int workers)
    {
        BackgroundJobs created = new BackgroundJobs(20, workers);
        registries.add(created);
        return created;
    }

    private void file(String path, String content) throws Exception
    {
        var disk = temporary.newFile().toPath();
        Files.writeString(disk, content, StandardCharsets.UTF_8);
        IFile file = mock(IFile.class);
        when(file.getName()).thenReturn(path.substring(path.lastIndexOf('/') + 1));
        when(file.getType()).thenReturn(IResource.FILE);
        when(file.getProjectRelativePath()).thenReturn(new Path(path));
        when(file.getLocation()).thenReturn(Path.fromOSString(disk.toString()));
        when(file.getCharset()).thenReturn(StandardCharsets.UTF_8.name());
        when(file.getContents()).thenAnswer(invocation -> {
            entered.countDown();
            try
            {
                gate.await();
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt(); // keep the flag: the walk must see it
                throw new IllegalStateException("interrupted"); //$NON-NLS-1$
            }
            return Files.newInputStream(disk);
        });
        files.add(file);
    }

    private String search(SearchInCodeTool tool, String... more)
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", context.name()); //$NON-NLS-1$
        params.put("query", "needle"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fullScan", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        for (int i = 0; i < more.length; i += 2)
        {
            params.put(more[i], more[i + 1]);
        }
        return tool.execute(params, name -> context, (resolved, path) -> true);
    }

    private static String jobId(String pending)
    {
        Matcher m = Pattern.compile("job `([0-9a-f-]{36})`").matcher(pending); //$NON-NLS-1$
        assertTrue(pending, m.find());
        return m.group(1);
    }

    private String pollDone(String jobId) throws Exception
    {
        JobSnapshot done = jobs.await(jobId, TimeUnit.SECONDS.toMillis(10));
        assertNotNull(done);
        assertEquals(Status.DONE, done.getStatus());
        return (String)done.getResult();
    }

    @Test
    public void searchInCode_fastScan_returnsInlineMarkdownUnchanged()
    {
        String result = search(new SearchInCodeTool(jobs), "waitSeconds", "5"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result, result.startsWith("## Search Results for \"needle\"")); //$NON-NLS-1$
        assertTrue(result, result.contains("**Total:** 2 matching lines in 2 files")); //$NON-NLS-1$
        assertFalse(result, result.contains("Pending")); //$NON-NLS-1$
        assertFalse(result, result.contains("Background job")); //$NON-NLS-1$
        assertEquals(result, search(new SearchInCodeTool(jobs))); // default wait: same bytes
    }

    /** The test's project has no EDT behind it, so its text index cannot be asked. */
    @Test
    public void searchInCode_withoutAnIndex_readsTheSavedFilesAndSaysSo()
    {
        String full = search(new SearchInCodeTool(jobs));
        for (String mode : List.of("full", "lines", "count", "files")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            String result = search(new SearchInCodeTool(jobs), "fullScan", "false", "outputMode", mode); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertTrue(result, result.contains("**Note:** EDT's text index was not used (")); //$NON-NLS-1$
            assertTrue(result, result.endsWith("), so the search went through the saved files.\n")); //$NON-NLS-1$
            assertTrue(result, result.startsWith(search(new SearchInCodeTool(jobs), "outputMode", mode))); //$NON-NLS-1$
        }
        assertFalse(full, full.contains("**Note:**")); //$NON-NLS-1$
    }

    @Test
    public void searchInCode_slowScan_returnsPendingJobIdWithinWait() throws Exception
    {
        gate = new CountDownLatch(1);
        String pending = search(new SearchInCodeTool(jobs), "waitSeconds", "1"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(pending, pending.startsWith("**Pending:** the search continues in background job")); //$NON-NLS-1$
        assertTrue(pending, pending.contains("do not call search_in_code again")); //$NON-NLS-1$
        assertTrue(pending, pending.contains("running")); //$NON-NLS-1$
        gate.countDown();
        String id = jobId(pending);
        String viaJob = pollDone(id);
        assertEquals(search(new SearchInCodeTool(jobs), "waitSeconds", "5"), viaJob); //$NON-NLS-1$ //$NON-NLS-2$
        String polled = new GetJobStatusTool(jobs).execute(Map.of("jobId", id)); //$NON-NLS-1$
        assertTrue(polled, polled.contains(viaJob.substring(0, 40)));
        assertTrue(polled, polled.contains("done")); //$NON-NLS-1$
    }

    @Test
    public void searchInCode_waitSecondsZero_returnsPendingImmediately() throws Exception
    {
        gate = new CountDownLatch(1);
        String pending = search(new SearchInCodeTool(jobs), "waitSeconds", "0"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(pending, pending.startsWith("**Pending:**")); //$NON-NLS-1$
        gate.countDown();
        pollDone(jobId(pending));
    }

    @Test
    public void searchInCode_waitSecondsOutOfRange_isActionableError()
    {
        gate = new CountDownLatch(1);
        for (String bad : List.of("-1", "26", "abc")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            String result = search(new SearchInCodeTool(jobs), "waitSeconds", bad); //$NON-NLS-1$
            assertTrue(result, result.contains(WAIT_ERROR));
            assertTrue(result, result.contains("'" + bad + "'")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
        }
        assertTrue(jobs.running().isEmpty());
    }

    @Test
    public void searchInCode_inputErrors_failBeforeJobCreation()
    {
        gate = new CountDownLatch(1); // a job created by mistake would stay running
        SearchInCodeTool tool = new SearchInCodeTool(jobs);
        assertTrue(search(tool, "isRegex", "true", "query", "(").contains("Invalid regex")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(search(tool, "outputMode", "bogus").contains("outputMode must be")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(search(tool, "metadataType", "nope").contains("Unknown metadataType")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(tool.execute(Map.of("projectName", "P"), name -> context, (r, p) -> true) //$NON-NLS-1$ //$NON-NLS-2$
            .contains("success\":false")); //$NON-NLS-1$
        String missing = tool.execute(Map.of("projectName", "Nope", "query", "x"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            name -> {
                try
                {
                    var c = ProjectContext.class.getDeclaredConstructor(String.class, IProject.class);
                    c.setAccessible(true);
                    return c.newInstance(name, null);
                }
                catch (ReflectiveOperationException e)
                {
                    throw new IllegalStateException(e);
                }
            }, (r, p) -> true);
        assertTrue(missing, missing.contains("success\":false")); //$NON-NLS-1$
        assertTrue(jobs.running().isEmpty());
    }

    @Test
    public void searchInCode_noFreeWorker_queuesAndReturnsPendingWithinWait() throws Exception
    {
        BackgroundJobs busy = registry(1);
        CountDownLatch hold = new CountDownLatch(1);
        busy.start("other_tool", 60_000L, "busy", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
            hold.await();
            return "x"; //$NON-NLS-1$
        });
        try
        {
            long started = System.nanoTime();
            String result = search(new SearchInCodeTool(busy), "waitSeconds", "1"); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started) < 5);
            assertTrue(result, result.startsWith("**Pending:**")); //$NON-NLS-1$
            String zero = search(new SearchInCodeTool(busy), "waitSeconds", "0"); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(zero, zero.startsWith("**Pending:**")); //$NON-NLS-1$
            assertEquals(3, busy.running().size());
            hold.countDown();
            JobSnapshot done = busy.await(jobId(result), TimeUnit.SECONDS.toMillis(10));
            assertEquals(Status.DONE, done.getStatus());
            assertTrue(((String)done.getResult()).contains("**Total:** 2 matching lines in 2 files")); //$NON-NLS-1$
        }
        finally
        {
            hold.countDown();
        }
    }

    @Test
    public void searchInCode_stoppedRegistry_isShuttingDownErrorAndScansNothing() throws Exception
    {
        BackgroundJobs stopped = registry(1);
        stopped.close();
        gate = new CountDownLatch(1); // a scan started by mistake would block here, not finish
        String result = search(new SearchInCodeTool(stopped), "waitSeconds", "0"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
        assertTrue(result, result.contains(McpConstants.HOST_SHUTTING_DOWN));
        assertTrue(result, result.contains(McpConstants.NOTHING_RAN));
        assertFalse(result, result.contains("Total:")); //$NON-NLS-1$
        assertEquals(1, entered.getCount()); // no file was opened
        // No registry at all (the bundle is stopping): the same answer.
        String none = search(new SearchInCodeTool(() -> null, SearchInCodeTool.JOB_TIMEOUT_MS), "waitSeconds", "0"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(none, none.contains(McpConstants.HOST_SHUTTING_DOWN));
    }

    @Test
    public void searchInCode_queueFull_isNothingRanErrorAndStoresNothing() throws Exception
    {
        BackgroundJobs full = new BackgroundJobs(2, 1);
        registries.add(full);
        CountDownLatch hold = new CountDownLatch(1);
        try
        {
            for (int i = 0; i < 2; i++)
            {
                full.start("other_tool", 60_000L, "busy", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                    hold.await();
                    return "x"; //$NON-NLS-1$
                });
            }
            String result = search(new SearchInCodeTool(full), "waitSeconds", "0"); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(result, result.contains(McpConstants.NOTHING_RAN));
            assertTrue(result, result.contains("Too many searches")); //$NON-NLS-1$
            assertTrue(result, result.contains(AgentTexts.retrySameCallIn(30)));
            assertFalse(result, result.contains("Pending")); //$NON-NLS-1$
            assertEquals(2, full.running().size());
            assertTrue(full.running().stream().noneMatch(j -> "search_in_code".equals(j.getOwningTool()))); //$NON-NLS-1$
        }
        finally
        {
            hold.countDown();
        }
    }

    @Test
    public void searchInCode_sharedRegistryRefusedAfterShutdown_untilRestart()
    {
        try
        {
            SearchInCodeJobs.shutdownShared();
            assertNull(SearchInCodeJobs.shared()); // a late poll must not create a registry nobody closes
            String status = new GetJobStatusTool().execute(Map.of("jobId", "no-such-job")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(status, status.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(search(new SearchInCodeTool()).contains(McpConstants.HOST_SHUTTING_DOWN));
            assertNull(SearchInCodeJobs.shared());
        }
        finally
        {
            SearchInCodeJobs.startShared();
        }
        BackgroundJobs reopened = SearchInCodeJobs.shared();
        assertNotNull(reopened);
        assertFalse(reopened.isClosed());
        SearchInCodeJobs.shutdownShared();
        SearchInCodeJobs.startShared();
    }

    @Test
    public void searchInCode_fastSearch_leavesNoRecordInRegistry() throws Exception
    {
        BackgroundJobs small = new BackgroundJobs(3, 2);
        registries.add(small);
        JobSnapshot other = small.start("other_tool", 60_000L, "done", progress -> "unread"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        small.await(other.getId(), TimeUnit.SECONDS.toMillis(10));
        SearchInCodeTool tool = new SearchInCodeTool(small);
        for (int i = 0; i < 6; i++)
        {
            assertTrue(search(tool).contains("**Total:** 2 matching lines in 2 files")); //$NON-NLS-1$
        }
        assertNotNull("another tool's unread result must survive fast searches", //$NON-NLS-1$
            small.get(other.getId()));
        assertEquals(Status.DONE, small.get(other.getId()).getStatus());
    }

    /** A queued job is ended by the cancelling call itself, so that call always sees it ended (#1370). */
    @Test
    public void searchInCode_cancelledCall_leavesTheCancelledJobReadable() throws Exception
    {
        BackgroundJobs busy = registry(1);
        CountDownLatch hold = new CountDownLatch(1);
        ActiveToolCall call = new ActiveToolCall(mock(ToolCallResponder.class), SearchInCodeTool.NAME, 1, null);
        String jobId;
        ServerRuntime server = mock(ServerRuntime.class);
        when(server.getExecutingToolCall()).thenReturn(call);
        Supplier<ServerRuntime> previous = ServerAccess.install(() -> server);
        try
        {
            busy.start("other_tool", 60_000L, "busy", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                hold.await();
                return "x"; //$NON-NLS-1$
            });
            SearchInCodeTool tool = new SearchInCodeTool(() -> {
                // The client's cancellation is in before the search waits for its job.
                call.select(ActiveToolCall.Outcome.CANCELLED, null);
                return busy;
            }, SearchInCodeTool.JOB_TIMEOUT_MS);
            String answer = search(tool, "waitSeconds", "25"); //$NON-NLS-1$ //$NON-NLS-2$
            Matcher id = Pattern.compile("[0-9a-f]{8}-[0-9a-f-]{27}").matcher(answer); //$NON-NLS-1$
            assertTrue(answer, id.find());
            jobId = id.group();
        }
        finally
        {
            ServerAccess.install(previous);
            hold.countDown();
        }
        String status = new GetJobStatusTool(busy).execute(Map.of("jobId", jobId)); //$NON-NLS-1$
        assertTrue(status, status.contains("| status | cancelled |")); //$NON-NLS-1$
    }

    @Test
    public void searchInCode_timedOutScan_failsWithNarrowItMessageAndNoResult() throws Exception
    {
        gate = new CountDownLatch(1);
        SearchInCodeTool tool = new SearchInCodeTool(jobs, 1000L);
        String pending = search(tool, "waitSeconds", "0"); //$NON-NLS-1$ //$NON-NLS-2$
        String id = jobId(pending);
        JobSnapshot failed = jobs.await(id, TimeUnit.SECONDS.toMillis(10));
        assertEquals(Status.FAILED, failed.getStatus());
        assertEquals(null, failed.getResult());
        assertTrue(failed.getErrorMessage(), failed.getErrorMessage().contains("Narrow it with objects, objectFqns, moduleTypes or metadataType")); //$NON-NLS-1$
        // A caller that is still waiting when the budget runs out is told the same, inline.
        String inline = search(tool, "waitSeconds", "5"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(inline, inline.contains("Narrow it with objects, objectFqns, moduleTypes or metadataType")); //$NON-NLS-1$
        assertTrue(inline, inline.contains("\"success\":false")); //$NON-NLS-1$
        assertFalse(inline, inline.contains("Total:")); //$NON-NLS-1$
    }

    @Test
    public void searchInCode_pollingAndCancelToolsFindJobsOfTheSearchRegistry() throws Exception
    {
        BackgroundJobs others = registry(1);
        BackgroundJobs searches = registry(2);
        gate = new CountDownLatch(1);
        String pending = search(new SearchInCodeTool(searches), "waitSeconds", "0"); //$NON-NLS-1$ //$NON-NLS-2$
        String id = jobId(pending);
        String status = new GetJobStatusTool(others, null, searches)
            .execute(Map.of("jobId", id, "waitSeconds", "0")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(status, status.contains(id));
        assertTrue(status, status.contains("running")); //$NON-NLS-1$
        CancelJobTool cancel = new CancelJobTool(others, null, searches);
        String preview = cancel.execute(Map.of("jobId", id)); //$NON-NLS-1$
        assertTrue(preview, preview.contains("search_in_code")); //$NON-NLS-1$
        assertTrue(entered.await(10, TimeUnit.SECONDS));
        String cancelled = cancel.execute(Map.of("jobId", id, "confirm", "true")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(cancelled, cancelled.toLowerCase().contains("cancel")); //$NON-NLS-1$
        gate.countDown();
        assertEquals(Status.CANCELLED, searches.await(id, TimeUnit.SECONDS.toMillis(5)).getStatus());
        assertTrue(new GetJobStatusTool(others, null, searches).execute(Map.of("jobId", id)) //$NON-NLS-1$
            .contains("cancelled")); //$NON-NLS-1$
    }

    @Test
    public void searchInCode_cancelledJob_isCancelledNotPartialSuccess() throws Exception
    {
        gate = new CountDownLatch(1);
        String pending = search(new SearchInCodeTool(jobs), "waitSeconds", "0"); //$NON-NLS-1$ //$NON-NLS-2$
        String id = jobId(pending);
        assertTrue(entered.await(10, TimeUnit.SECONDS));
        String cancelled = new CancelJobTool(jobs).execute(Map.of("jobId", id, "confirm", "true")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(cancelled, cancelled.toLowerCase().contains("cancel")); //$NON-NLS-1$
        gate.countDown();
        JobSnapshot snapshot = jobs.await(id, TimeUnit.SECONDS.toMillis(5));
        assertEquals(Status.CANCELLED, snapshot.getStatus());
        assertEquals(null, snapshot.getResult());
        assertEquals(Status.CANCELLED, jobs.get(id).getStatus());
    }
}
