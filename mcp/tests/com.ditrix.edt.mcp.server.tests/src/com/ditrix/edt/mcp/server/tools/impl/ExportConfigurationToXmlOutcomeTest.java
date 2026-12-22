// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.tools.exportxml.ExportSupport;
import com.ditrix.edt.mcp.server.tools.exportxml.XmlExport;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;

import static org.junit.Assert.*;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.AllowedRootsFixture;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BinaryToXmlConverter;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.google.gson.JsonParser;

/** Every bounded exit must preserve the observed export stage and revoke retained work. */
@RunWith(Parameterized.class)
public class ExportConfigurationToXmlOutcomeTest
{
    @org.junit.ClassRule
    public static final AllowedRootsFixture ALLOWED_ROOTS = new AllowedRootsFixture();

    @Parameters(name = "{0}/{1}") //$NON-NLS-1$
    public static Collection<Object[]> cases()
    {
        List<Object[]> cases = new ArrayList<>();
        for (BoundedJob.Outcome outcome : BoundedJob.Outcome.values())
        {
            for (String stage : List.of("queued", "revoked", "entered", "success", "refusal")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            {
                cases.add(new Object[] {stage, outcome});
            }
            for (String stage : List.of("prepare-failure", "prepared-deadline", "prepared-cancel", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "native-interrupt", "native-cancel", "success-publish-throw", "success-cleanup-failure")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            {
                cases.add(new Object[] {stage, outcome});
            }
        }
        for (String stage : List.of("scheduler", "deadline", "commit", "project", "native", "native-linkage")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        {
            cases.add(new Object[] {stage, BoundedJob.Outcome.COMPLETED});
        }
        return cases;
    }

    private final String stage;
    private final BoundedJob.Outcome outcome;

    public ExportConfigurationToXmlOutcomeTest(String stage, BoundedJob.Outcome outcome)
    {
        this.stage = stage;
        this.outcome = outcome;
    }

    @Test
    public void outcomeUsesOnlyObservedEntryAndCompletion() throws Exception
    {
        Path parent = Files.createTempDirectory("export-outcome"); //$NON-NLS-1$
        Path output = parent.resolve("out"); //$NON-NLS-1$
        AtomicLong budget = new AtomicLong(10_000);
        ScriptedSupport support = new ScriptedSupport(budget);
        try
        {
            if (stage.equals("success-cleanup-failure")) { Files.createDirectory(output); } //$NON-NLS-1$
            XmlExport tool = new XmlExport(support,
                (name, remaining) -> List.of(), ms -> true);
            Method run = XmlExport.class.getDeclaredMethod("runExport", //$NON-NLS-1$
                String.class, Path.class, ProgressReporter.class);
            run.setAccessible(true);
            String result = (String)run.invoke(tool, "Test", output, new ProgressReporter() //$NON-NLS-1$
            {
                @Override public void add(String message) { }
                @Override public boolean tryCommit() { return !stage.equals("commit"); } //$NON-NLS-1$
                @Override public long remainingMillis() { return budget.get(); }
            });
            if (stage.startsWith("prepare") //$NON-NLS-1$
                || List.of("queued", "revoked", "scheduler", "deadline", "commit", "project").contains(stage)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            {
                assertTrue(result, result.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
                assertFalse(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
                assertEquals(0, support.api.calls);
                assertFalse(Files.exists(output));
                if (support.retained != null) { support.retained.run(null); }
                assertEquals(0, support.api.calls);
                assertFalse(Files.exists(output));
                if (stage.equals("project")) //$NON-NLS-1$
                {
                    assertTrue(result, result.contains("Project missing. Use list_projects.")); //$NON-NLS-1$
                    assertFalse(result, result.contains("Check EDT services")); //$NON-NLS-1$
                }
            }
            else if (stage.equals("entered") || stage.startsWith("native")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                var error = JsonParser.parseString(result).getAsJsonObject();
                assertTrue(result, error.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
                assertFalse(result, result.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
                assertEquals(1, support.api.calls);
                for (String key : List.of("buildWait", "validation", "projectBuildFailed", "mutationCommitted")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                {
                    assertFalse(result, error.has(key));
                }
                if (stage.equals("native-linkage")) //$NON-NLS-1$
                {
                    // An Error after entry keeps the entered classification and its recovery guidance.
                    assertTrue(result, result.contains("NoClassDefFoundError") //$NON-NLS-1$
                        || result.contains("native class missing")); //$NON-NLS-1$
                    assertTrue(result, result.contains("inspect outputPath")); //$NON-NLS-1$
                    assertFalse(Files.exists(output));
                }
                if (stage.equals("native")) //$NON-NLS-1$
                {
                    assertTrue(result, error.getAsJsonObject("operationError").get("error") //$NON-NLS-1$ //$NON-NLS-2$
                        .getAsString().contains("native refused")); //$NON-NLS-1$
                }
            }
            else
            {
                assertFalse(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
                if (stage.startsWith("success")) //$NON-NLS-1$
                {
                    assertTrue(result, result.contains("status: success")); //$NON-NLS-1$
                    assertEquals(1, support.api.calls);
                    assertEquals("<Metadata/>", Files.readString(output.resolve("Configuration.xml"))); //$NON-NLS-1$ //$NON-NLS-2$
                    if (stage.equals("success-cleanup-failure")) //$NON-NLS-1$
                    {
                        assertTrue(result, result.contains("Warning: export is published")); //$NON-NLS-1$
                    }
                }
                else
                {
                    assertTrue(result, result.contains("attempted twice")); //$NON-NLS-1$
                    assertFalse(JsonParser.parseString(result).getAsJsonObject().get("success").getAsBoolean()); //$NON-NLS-1$
                    assertEquals(2, support.api.calls);
                }
            }
            if (stage.equals("native-interrupt")) //$NON-NLS-1$
            {
                assertTrue(Thread.currentThread().isInterrupted());
            }
            if (stage.equals("native-interrupt") || stage.equals("native-cancel")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                assertFalse(result, result.contains("operationError")); //$NON-NLS-1$
            }
            if (stage.startsWith("prepared")) //$NON-NLS-1$
            {
                assertTrue(result, result.contains("\"filesystemPrepared\":true")); //$NON-NLS-1$
            }
            if (outcome == BoundedJob.Outcome.INTERRUPTED)
            {
                assertTrue(Thread.currentThread().isInterrupted());
            }
        }
        finally
        {
            Thread.interrupted();
            assertTrue(BinaryToXmlConverter.deleteQuietly(parent));
        }
    }

    private final class ScriptedSupport extends ExportSupport
    {
        final AtomicLong budget;
        final ExportApi api = new ExportApi();
        BoundedJob.IBoundedWork retained;
        Runnable revoke;

        ScriptedSupport(AtomicLong budget) { this.budget = budget; }

        @Override protected boolean requireProject(String name)
        {
            if (stage.equals("project")) //$NON-NLS-1$
            {
                throw new IllegalArgumentException("Project missing. Use list_projects."); //$NON-NLS-1$
            }
            return false;
        }

        @Override protected Object exportApi() { return api; }
        @Override protected boolean outsideWorkspace(Path path) { return false; }
        @Override protected Path protectedOverlap(Path path) { return WorkspacePaths.protectedOverlap(path, List.of(), null); }

        @Override protected Path publish(Path staging, Path output, java.nio.file.attribute.BasicFileAttributes expected, boolean emptyOnly,
            java.util.function.Consumer<Path> published) throws java.io.IOException
        {
            Path retired = super.publish(staging, output, expected, emptyOnly, published);
            if (stage.equals("success-publish-throw")) //$NON-NLS-1$
            {
                throw new java.io.IOException("auxiliary failure after observed publication"); //$NON-NLS-1$
            }
            return retired;
        }

        @Override protected boolean cleanRetired(Path retired)
        {
            return !stage.equals("success-cleanup-failure") && super.cleanRetired(retired); //$NON-NLS-1$
        }

        @Override protected Path prepareStage(Path output, Runnable prepared) throws java.io.IOException
        {
            if (stage.equals("prepare-failure")) { throw new java.io.IOException("mkdir refused"); } //$NON-NLS-1$ //$NON-NLS-2$
            Path staging = super.prepareStage(output, prepared);
            if (stage.equals("prepared-deadline")) { budget.set(0); } //$NON-NLS-1$
            if (stage.equals("prepared-cancel")) { revoke.run(); } //$NON-NLS-1$
            return staging;
        }

        @Override protected BoundedJob.Result runBounded(String name, long timeoutMs, BoundedJob.IBoundedWork work,
            Runnable beforeCancellation, Runnable completion)
        {
            assertEquals(budget.get(), timeoutMs);
            retained = work;
            revoke = beforeCancellation;
            if (stage.equals("scheduler")) { completion.run(); throw new IllegalStateException("schedule failed"); } //$NON-NLS-1$ //$NON-NLS-2$
            if (stage.equals("deadline")) { budget.set(0); } //$NON-NLS-1$
            if (stage.equals("revoked")) { beforeCancellation.run(); } //$NON-NLS-1$
            api.onEntry = stage.equals("entered") ? beforeCancellation : () -> { }; //$NON-NLS-1$
            try
            {
                if (!stage.equals("queued")) { work.run(null); } //$NON-NLS-1$
                // A late cancellation, deadline, failure or wait outcome cannot replace completion.
                beforeCancellation.run();
                if (outcome == BoundedJob.Outcome.INTERRUPTED) { Thread.currentThread().interrupt(); }
                var constructor = BoundedJob.Result.class.getDeclaredConstructor(
                    BoundedJob.Outcome.class, long.class, Throwable.class);
                constructor.setAccessible(true);
                return constructor.newInstance(outcome, 0L, new IllegalStateException("late wait failure")); //$NON-NLS-1$
            }
            catch (Exception e)
            {
                throw new AssertionError(e);
            }
            finally
            {
                completion.run();
            }
        }
    }

    /** The reflection boundary is public; it writes real bytes rather than claiming a successful export. */
    public final class ExportApi
    {
        int calls;
        Runnable onEntry = () -> { };

        public void exportProject(String name, Path output) throws Exception
        {
            calls++;
            onEntry.run();
            if (stage.equals("native-interrupt")) { throw new InterruptedException("native interrupted"); } //$NON-NLS-1$ //$NON-NLS-2$
            if (stage.equals("native-cancel")) { throw new org.eclipse.core.runtime.OperationCanceledException(); } //$NON-NLS-1$
            if (stage.equals("native")) { throw new IllegalStateException("native refused"); } //$NON-NLS-1$ //$NON-NLS-2$
            if (stage.equals("native-linkage")) { throw new NoClassDefFoundError("native class missing"); } //$NON-NLS-1$ //$NON-NLS-2$
            if (!stage.equals("refusal")) //$NON-NLS-1$
            {
                Files.writeString(output.resolve("Configuration.xml"), "<Metadata/>"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
    }
}
