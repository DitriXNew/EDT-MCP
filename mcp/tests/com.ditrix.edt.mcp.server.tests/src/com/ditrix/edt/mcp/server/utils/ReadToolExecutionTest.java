// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;

import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.host.HostKind;

public class ReadToolExecutionTest
{
    @Test public void failedMetadataWriteDrainsAfterHostDispatchAndWorkspaceRuleRelease() throws Exception
    {
        String saved = System.getProperty("eclipse.application");
        try (var workbench = new ReadTestWorkbench())
        {
            boolean[] onSwt = {false};
            org.mockito.Mockito.doAnswer(call -> {
                onSwt[0] = true;
                try { ((Runnable)call.getArgument(0)).run(); }
                finally { onSwt[0] = false; }
                return null;
            }).when(workbench.display).syncExec(org.mockito.ArgumentMatchers.any());
            for (String host : java.util.List.of(HostKind.APPLICATION_ID, "org.eclipse.ui.ide.workbench"))
            {
                System.setProperty("eclipse.application", host);
                int[] waits = {0};
                var workspace = org.eclipse.core.resources.ResourcesPlugin.getWorkspace();
                var tool = new com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool()
                {
                    @Override public String getName() { return "test_failed_writer"; }
                    @Override public String getDescription() { return "test"; }
                    @Override public String getInputSchema() { return "{}"; }
                    @Override protected String executeOnUiThread(java.util.Map<String, String> params) throws Exception
                    {
                        assertEquals(HostKind.current() == HostKind.WINDOWED, onSwt[0]);
                        workspace.run(monitor -> {
                            assertNotNull(org.eclipse.core.runtime.jobs.Job.getJobManager().currentRule());
                            com.ditrix.edt.mcp.server.utils.WriteScope.recordWrite("WriteTarget");
                        }, workspace.getRoot(), org.eclipse.core.resources.IWorkspace.AVOID_UPDATE, null);
                        return com.ditrix.edt.mcp.server.protocol.ToolResult.error("Later dependency failed").toJson();
                    }
                    @Override protected IExportEnvironment exportEnvironment()
                    {
                        return (project, budget) -> {
                            assertFalse("The host dispatch must return before draining", onSwt[0]);
                            assertNull(org.eclipse.swt.widgets.Display.getCurrent());
                            assertNull(org.eclipse.core.runtime.jobs.Job.getJobManager().currentRule());
                            assertEquals("WriteTarget", project);
                            waits[0]++;
                            return BuildUtils.DiskExportState.DRAINED;
                        };
                    }
                };
                String answer = tool.execute(java.util.Map.of());
                assertEquals(host + ": " + answer, 1, waits[0]);
                assertEquals(com.google.gson.JsonParser.parseString(
                    com.ditrix.edt.mcp.server.protocol.ToolResult.errorAfterMutation("Later dependency failed").toJson()),
                    com.google.gson.JsonParser.parseString(answer));
            }
        }
        finally
        {
            if (saved == null) System.clearProperty("eclipse.application");
            else System.setProperty("eclipse.application", saved);
        }
    }

    @Test public void aHeadlessReadCannotReturnALiveBmObject() throws Exception
    {
        try (var fixture = new HeadlessReadFixture())
        {
            var live = org.mockito.Mockito.mock(com._1c.g5.v8.bm.core.IBmObject.class);
            org.mockito.Mockito.when(live.bmIsTransient()).thenReturn(false);
            var failure = assertThrows(AssertionError.class, () ->
                ReadToolExecution.readOnHost(fixture.project(), "bad preparation", () -> live));
            assertTrue(failure.getMessage(), failure.getMessage().contains("live IBmObject"));
        }
    }

    @Test public void readValueGuardChecksRecordsAndContainersAndAllowsDetachedCopies()
    {
        record Value(Object nested) { }
        var live = org.mockito.Mockito.mock(com._1c.g5.v8.bm.core.IBmObject.class);
        org.mockito.Mockito.when(live.bmIsTransient()).thenReturn(false);
        assertThrows(AssertionError.class, () -> ReadBoundaryAssertions.assertNoLiveBmValue(
            new Value(java.util.Map.of("objects", java.util.List.of(live)))));
        ReadBoundaryAssertions.assertNoLiveBmValue(new Value(java.util.List.of("name", 17L)));
        ReadBoundaryAssertions.assertNoLiveBmValue(
            com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory.eINSTANCE.createCatalog());
        var description = com._1c.g5.v8.dt.mcore.McoreFactory.eINSTANCE.createTypeDescription();
        var type = org.mockito.Mockito.mock(com._1c.g5.v8.dt.mcore.Type.class,
            org.mockito.Mockito.withSettings().extraInterfaces(com._1c.g5.v8.bm.core.IBmObject.class,
                org.eclipse.emf.ecore.InternalEObject.class));
        description.getTypes().add(type);
        assertThrows(AssertionError.class, () -> ReadBoundaryAssertions.assertNoLiveBmValue(description));
    }

    @Test public void onlyTheNamedFormRenameReadMayReturnItsDirectNativeTarget()
    {
        var target = org.mockito.Mockito.mock(com._1c.g5.v8.dt.mcore.NamedElement.class,
            org.mockito.Mockito.withSettings().extraInterfaces(com._1c.g5.v8.bm.core.IBmObject.class));
        ReadBoundaryAssertions.assertPreparationResult("Prepare form element rename", target);
        assertThrows(AssertionError.class, () -> ReadBoundaryAssertions.assertNoLiveBmValue(target));
        assertThrows(AssertionError.class, () -> ReadBoundaryAssertions.assertPreparationResult("Other read", target));
        record Wrapped(Object target) { }
        assertThrows(AssertionError.class, () -> ReadBoundaryAssertions.assertPreparationResult(
            "Prepare form element rename", new Wrapped(target)));
    }

    @Test public void windowedHierarchyChunksRunOnTheCallerEachInItsOwnBmRead() throws Exception
    {
        try (var fixture = new HeadlessReadFixture(); var workbench = new ReadTestWorkbench())
        {
            System.setProperty("eclipse.application", "org.eclipse.ui.ide.workbench");
            var method = com.ditrix.edt.mcp.server.tools.hierarchy.CallHierarchyService.class
                .getDeclaredMethod("transitiveExecutor", String.class);
            method.setAccessible(true);
            @SuppressWarnings("unchecked")
            var executor = (java.util.function.Consumer<Runnable>)method.invoke(null, fixture.name());
            Thread caller = Thread.currentThread();
            int[] runs = {0};
            Runnable chunk = () -> {
                assertSame(caller, Thread.currentThread());
                assertEquals(1, fixture.depth);
                runs[0]++;
            };
            executor.accept(chunk);
            executor.accept(chunk);
            assertEquals(2, runs[0]);
            assertEquals("one BM read per chunk", 2, fixture.reads);
            org.mockito.Mockito.verify(workbench.display, org.mockito.Mockito.never())
                .syncExec(org.mockito.ArgumentMatchers.any());
            org.mockito.Mockito.verify(workbench.display, org.mockito.Mockito.never())
                .asyncExec(org.mockito.ArgumentMatchers.any());
        }
    }

    @Test(timeout = 30_000) public void parseSlotsBoundConcurrentParses() throws Exception
    {
        var slots = new java.util.concurrent.Semaphore(2, true);
        var active = new java.util.concurrent.atomic.AtomicInteger();
        var peak = new java.util.concurrent.atomic.AtomicInteger();
        var entered = new java.util.concurrent.CountDownLatch(2);
        var finish = new java.util.concurrent.CountDownLatch(1);
        java.util.List<Thread> workers = new java.util.ArrayList<>();
        for (int i = 0; i < 4; i++)
        {
            Thread worker = new Thread(() -> ReadToolExecution.withParseSlot(slots, () -> {
                peak.accumulateAndGet(active.incrementAndGet(), Math::max);
                entered.countDown();
                try { finish.await(); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                active.decrementAndGet();
                return null;
            }));
            workers.add(worker);
            worker.start();
        }
        entered.await();
        while (slots.getQueueLength() < 2) { Thread.onSpinWait(); }
        assertEquals(2, active.get());
        finish.countDown();
        for (Thread worker : workers) { worker.join(); }
        assertEquals(2, peak.get());
        assertEquals(2, slots.availablePermits());
    }

    @Test public void parseSlotIsReleasedOnFailureAndNotTakenTwiceWhenNested()
    {
        var slots = new java.util.concurrent.Semaphore(1, true);
        var failure = new IllegalStateException("parse failed");
        assertSame(failure, assertThrows(IllegalStateException.class, () ->
            ReadToolExecution.withParseSlot(slots, () -> ReadToolExecution.withParseSlot(slots, () -> {
                assertEquals(0, slots.availablePermits());
                throw failure;
            }))));
        assertEquals(1, slots.availablePermits());
    }

    @Test(timeout = 30_000) public void interruptedWaitForAParseSlotRefusesKeepsTheFlagAndTakesNoSlot() throws Exception
    {
        var slots = new java.util.concurrent.Semaphore(1, true);
        slots.acquire();
        var outcome = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        boolean[] ran = {false};
        boolean[] flagKept = {false};
        Thread waiter = new Thread(() -> {
            try { ReadToolExecution.withParseSlot(slots, () -> ran[0] = true); }
            catch (RuntimeException e) { outcome.set(e); flagKept[0] = Thread.currentThread().isInterrupted(); }
        });
        waiter.start();
        while (slots.getQueueLength() == 0) { Thread.onSpinWait(); }
        waiter.interrupt();
        waiter.join();
        assertFalse(ran[0]);
        assertTrue(flagKept[0]);
        assertNotNull(Refusals.messageOf(outcome.get()));
        assertTrue(outcome.get().getMessage(), outcome.get().getMessage().contains("Retry the call"));
        assertEquals(0, slots.availablePermits());
        slots.release();
        assertEquals(1, slots.availablePermits());
    }

    @Test(timeout = 30_000) public void boundedParseAnswersInTimeHoldingASlotAndRethrowsAFailure()
    {
        var slots = new java.util.concurrent.Semaphore(1, true);
        assertEquals("footer", ReadToolExecution.parseBy(slots, "bounded parse", new BoundedJob.Deadline(60_000), () -> {
            assertEquals(0, slots.availablePermits());
            return "footer";
        }));
        assertEquals(1, slots.availablePermits());
        var failure = new IllegalStateException("parse failed");
        assertSame(failure, assertThrows(IllegalStateException.class, () ->
            ReadToolExecution.parseBy(slots, "bounded parse", new BoundedJob.Deadline(60_000), () -> { throw failure; })));
        assertEquals(1, slots.availablePermits());
    }

    /** The workbench is asked once the BM read has ended: the UI thread may be waiting for that transaction. */
    @Test(timeout = 30_000) public void aSavedParseAsksTheWorkbenchOnlyAfterItsBmRead()
    {
        var slots = new java.util.concurrent.Semaphore(1, true);
        var inRead = new java.util.concurrent.atomic.AtomicBoolean();
        var askedInRead = new java.util.concurrent.atomic.AtomicReference<Boolean>();
        var worker = new java.util.concurrent.atomic.AtomicReference<Thread>();
        String answer = ReadToolExecution.parseSavedBy(slots, "bounded parse", new BoundedJob.Deadline(60_000),
            read -> {
                worker.set(Thread.currentThread());
                String text = read.get();
                askedInRead.set(inRead.get());
                return text + " + note";
            },
            read -> {
                inRead.set(true);
                try { return read.get(); } finally { inRead.set(false); }
            },
            () -> {
                assertSame("the scope and the parse share the job worker", worker.get(), Thread.currentThread());
                return "footer";
            });
        assertEquals("footer + note", answer);
        assertEquals(Boolean.FALSE, askedInRead.get());
    }

    @Test(timeout = 30_000) public void boundedParseGivesUpWhileEverySlotIsHeldAndNeverRunsTheWork() throws Exception
    {
        var slots = new java.util.concurrent.Semaphore(1, true);
        slots.acquire();
        var now = new java.util.concurrent.atomic.AtomicLong();
        var ran = new java.util.concurrent.atomic.AtomicBoolean();
        var answer = new java.util.concurrent.atomic.AtomicReference<Object>("unset");
        // The clock stands still until the worker is seen waiting for the slot: the deadline cannot pass earlier.
        Thread caller = new Thread(() -> answer.set(ReadToolExecution.parseBy(slots, "bounded parse",
            new BoundedJob.Deadline(50, now::get), () -> {
                ran.set(true);
                return "late";
            })));
        caller.start();
        awaitCondition(slots::hasQueuedThreads, "the worker never queued for the slot");
        now.set(java.util.concurrent.TimeUnit.MINUTES.toNanos(1));
        caller.join(10_000);
        assertFalse(caller.isAlive());
        assertNull(answer.get());
        awaitCondition(() -> !slots.hasQueuedThreads(), "the abandoned worker still waits for the slot");
        assertEquals(0, slots.availablePermits());
        slots.release();
        assertEquals(1, slots.availablePermits());
        assertFalse("work that missed its deadline must not run", ran.get());
    }

    private static void awaitCondition(java.util.function.BooleanSupplier condition, String failure)
    {
        long end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean())
        {
            assertTrue(failure, System.nanoTime() - end < 0);
            Thread.onSpinWait();
        }
    }

    @Test(timeout = 30_000) public void abandonedBoundedParseReleasesItsSlotWhenItsParseEnds() throws Exception
    {
        var slots = new java.util.concurrent.Semaphore(1, true);
        var now = new java.util.concurrent.atomic.AtomicLong();
        var release = new java.util.concurrent.CountDownLatch(1);
        var worker = new java.util.concurrent.atomic.AtomicReference<Thread>();
        assertNull(ReadToolExecution.parseBy(slots, "bounded parse", new BoundedJob.Deadline(50, now::get), () -> {
            worker.set(Thread.currentThread());
            now.set(java.util.concurrent.TimeUnit.MINUTES.toNanos(1));
            try { release.await(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return "late";
        }));
        assertNotSame(Thread.currentThread(), worker.get());
        assertEquals("the abandoned parse still holds its slot", 0, slots.availablePermits());
        release.countDown();
        assertTrue(slots.tryAcquire(10, java.util.concurrent.TimeUnit.SECONDS));
    }

    @Test public void parseSlotIsReleasedWhenTheParseIsInterrupted()
    {
        var slots = new java.util.concurrent.Semaphore(1, true);
        try
        {
            assertThrows(org.eclipse.core.runtime.OperationCanceledException.class, () ->
                ReadToolExecution.withParseSlot(slots, () -> {
                    Thread.currentThread().interrupt();
                    throw new org.eclipse.core.runtime.OperationCanceledException();
                }));
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(1, slots.availablePermits());
        }
        finally { Thread.interrupted(); }
    }

    @Test public void nestedPreparationBorrowsTheCapturedModelOnlyWhileItsReadIsActive() throws Exception
    {
        try (var fixture = new HeadlessReadFixture())
        {
            var manager = com.ditrix.edt.mcp.server.Activator.getDefault().getBmModelManager();
            org.mockito.Mockito.when(manager.getModel(fixture.project())).thenReturn(fixture.model).thenReturn(null);
            String result = ReadToolExecution.readOnHost(fixture.project(), "outer read", () ->
                ReadToolExecution.readOnHost(fixture.project(), "nested preparation", () -> {
                    assertEquals(1, fixture.depth);
                    return fixture.config.getCommonModules().get(0).getName();
                }));
            assertEquals("EnglishName", result);
            assertEquals(1, fixture.reads);
            org.mockito.Mockito.verify(manager, org.mockito.Mockito.times(1)).getModel(fixture.project());
            var refusal = assertThrows(IllegalStateException.class, () ->
                ReadToolExecution.readOnHost(fixture.project(), "next request", () -> "must not run"));
            assertTrue(refusal.getMessage(), refusal.getMessage().contains("BM model is unavailable"));
            assertEquals(0, fixture.depth);
            org.mockito.Mockito.verify(manager, org.mockito.Mockito.times(2)).getModel(fixture.project());
        }
    }

    @Test public void failedPreparationReleasesItsCapturedModel() throws Exception
    {
        try (var fixture = new HeadlessReadFixture())
        {
            var manager = com.ditrix.edt.mcp.server.Activator.getDefault().getBmModelManager();
            org.mockito.Mockito.when(manager.getModel(fixture.project())).thenReturn(fixture.model).thenReturn(null);
            var failure = new IllegalArgumentException("failed preparation");
            assertSame(failure, assertThrows(IllegalArgumentException.class, () ->
                ReadToolExecution.readOnHost(fixture.project(), "outer read", () ->
                    ReadToolExecution.readOnHost(fixture.project(), "nested preparation", () -> { throw failure; }))));
            assertEquals(0, fixture.depth);
            assertThrows(IllegalStateException.class, () ->
                ReadToolExecution.readOnHost(fixture.project(), "next request", () -> "must not run"));
            org.mockito.Mockito.verify(manager, org.mockito.Mockito.times(2)).getModel(fixture.project());
        }
    }

    @Test public void metadataWriterRetainsCapturedWorkbenchDisplay() throws Exception
    {
        String saved = System.getProperty("eclipse.application");
        try (var first = new ReadTestWorkbench())
        {
            System.setProperty("eclipse.application", "org.eclipse.ui.ide.workbench");
            var executor = ReadToolExecution.workbenchExecutor();
            try (var second = new ReadTestWorkbench())
            {
                int[] runs = {0};
                executor.accept(() -> runs[0]++);
                assertEquals(1, runs[0]);
                org.mockito.Mockito.verify(first.display).syncExec(org.mockito.ArgumentMatchers.any());
                org.mockito.Mockito.verify(second.display, org.mockito.Mockito.never())
                    .syncExec(org.mockito.ArgumentMatchers.any());
            }
        }
        finally
        {
            if (saved == null) System.clearProperty("eclipse.application");
            else System.setProperty("eclipse.application", saved);
        }
    }

    @Test public void configurationPropertiesRunsInlineOnDefaultDisplayThread() throws Exception
    {
        String saved = System.getProperty("eclipse.application");
        var field = org.eclipse.swt.widgets.Display.class.getDeclaredField("Default"); field.setAccessible(true);
        Object previous = field.get(null);
        var display = org.mockito.Mockito.mock(org.eclipse.swt.widgets.Display.class);
        org.mockito.Mockito.when(display.getThread()).thenReturn(Thread.currentThread());
        try
        {
            field.set(null, display);
            System.setProperty("eclipse.application", "org.eclipse.ui.ide.workbench");
            int[] runs = {0};
            ReadToolExecution.dispatchOnDefaultDisplay(() -> runs[0]++);
            assertEquals(1, runs[0]);
            org.mockito.Mockito.verify(display, org.mockito.Mockito.never()).syncExec(org.mockito.ArgumentMatchers.any());
        }
        finally
        {
            field.set(null, previous);
            if (saved == null) System.clearProperty("eclipse.application");
            else System.setProperty("eclipse.application", saved);
        }
    }

    @Test public void dcsKeepsTheDefaultDisplayCapturedAtAdmission() throws Exception
    {
        String saved = System.getProperty("eclipse.application");
        var field = org.eclipse.swt.widgets.Display.class.getDeclaredField("Default"); field.setAccessible(true);
        Object previous = field.get(null);
        var first = org.mockito.Mockito.mock(org.eclipse.swt.widgets.Display.class);
        var second = org.mockito.Mockito.mock(org.eclipse.swt.widgets.Display.class);
        try
        {
            field.set(null, first);
            System.setProperty("eclipse.application", "org.eclipse.ui.ide.workbench");
            var executor = ReadToolExecution.defaultDisplayExecutor();
            field.set(null, second);
            Runnable work = () -> { };
            executor.accept(work);
            org.mockito.Mockito.verify(first).syncExec(work);
            org.mockito.Mockito.verify(second, org.mockito.Mockito.never()).syncExec(org.mockito.ArgumentMatchers.any());
        }
        finally
        {
            field.set(null, previous);
            if (saved == null) System.clearProperty("eclipse.application");
            else System.setProperty("eclipse.application", saved);
        }
    }

    @Test public void currentDisplayQueryValidationDoesNotDispatchToDefault() throws Exception
    {
        var current = org.mockito.Mockito.mock(org.eclipse.swt.widgets.Display.class);
        var other = org.mockito.Mockito.mock(org.eclipse.swt.widgets.Display.class);
        Class<?> type = org.eclipse.swt.widgets.Display.class;
        var displays = type.getDeclaredField("Displays"); displays.setAccessible(true);
        var defaultDisplay = type.getDeclaredField("Default"); defaultDisplay.setAccessible(true);
        var thread = type.getDeclaredField("thread"); thread.setAccessible(true);
        Object previousDisplays = displays.get(null), previousDefault = defaultDisplay.get(null);
        String application = System.getProperty("eclipse.application");
        try
        {
            thread.set(current, Thread.currentThread());
            displays.set(null, new org.eclipse.swt.widgets.Display[] { current });
            defaultDisplay.set(null, other);
            System.setProperty("eclipse.application", "org.eclipse.ui.ide.workbench");
            int[] runs = {0};
            new QueryValidationService().dispatch(() -> runs[0]++);
            assertEquals(1, runs[0]);
            org.mockito.Mockito.verifyNoMoreInteractions(other);
            org.mockito.Mockito.verifyNoMoreInteractions(current);
        }
        finally
        {
            displays.set(null, previousDisplays); defaultDisplay.set(null, previousDefault);
            if (application == null) System.clearProperty("eclipse.application");
            else System.setProperty("eclipse.application", application);
        }
    }

    @Test public void headlessOptionalDispatchAndRenderingNeverCreateSwt() throws Exception
    {
        String previous = System.getProperty("eclipse.application");
        try
        {
            System.setProperty("eclipse.application", HostKind.APPLICATION_ID);
            Thread caller = Thread.currentThread();
            ReadToolExecution.dispatchOnDefaultDisplay(() -> assertSame(caller, Thread.currentThread()));
            assertTrue(ReadToolExecution.dispatchAsync(() -> assertSame(caller, Thread.currentThread())));
            assertTrue(ReadToolExecution.defaultDisplayAvailable());
            assertFalse(ReadToolExecution.dispatchRendering(() -> fail("Headless renderer reached SWT")));
        }
        finally
        {
            if (previous == null) System.clearProperty("eclipse.application");
            else System.setProperty("eclipse.application", previous);
        }
    }

    @Test public void callerThreadReadRetainsBmBoundaryForEnglishAndCyrillicNames() throws Exception
    {
        try (var fixture = new HeadlessReadFixture())
        {
            Thread caller = Thread.currentThread();
            for (String name : new String[] { "EnglishName", "Код" })
            {
                ReadToolExecution.dispatchRead(fixture.name(), "headless read " + name, () -> {
                    assertSame(caller, Thread.currentThread());
                    assertTrue(fixture.depth > 0);
                    assertTrue(fixture.config.getCommonModules().stream().anyMatch(m -> m.getName().equals(name)));
                });
            }
            assertEquals(2, fixture.reads);
        }
    }

    @Test public void headlessDispatchCannotReachUiAndKeepsTheCallingThread()
    {
        Thread caller = Thread.currentThread();
        boolean[] ran = {false};
        ReadToolExecution.dispatch(HostKind.HEADLESS, () -> {
            assertSame(caller, Thread.currentThread()); ran[0] = true;
        }, work -> { throw new AssertionError("Headless dispatch reached UI"); });
        assertTrue(ran[0]);
    }

    @Test public void windowedDispatchStillUsesTheUiExecutorOnce()
    {
        int[] count = {0, 0};
        ReadToolExecution.dispatch(HostKind.WINDOWED, () -> count[0]++, work -> { count[1]++; work.run(); });
        assertArrayEquals(new int[] {1, 1}, count);
    }

    @Test public void coreExecutorHasNoPlatformUiOrDisplayLinkage() throws Exception
    {
        try (var bytes = ReadToolExecution.class.getResourceAsStream("ReadToolExecution.class"))
        {
            String constants = new String(bytes.readAllBytes(), StandardCharsets.ISO_8859_1);
            assertFalse(constants, constants.contains("org/eclipse/ui/PlatformUI"));
            assertFalse(constants, constants.contains("org/eclipse/swt/widgets/Display"));
        }
    }

    @Test public void missingModelRefusesWithProjectAndRecoveryAdvice() throws Exception
    {
        try (var fixture = new HeadlessReadFixture())
        {
            org.mockito.Mockito.when(com.ditrix.edt.mcp.server.Activator.getDefault().getBmModelManager()).thenReturn(null);
            String result = fixture.call(new com.ditrix.edt.mcp.server.tools.impl.GetMetadataObjectsTool(), java.util.Map.of());
            assertTrue(result, result.contains("BM model is unavailable"));
            assertTrue(result, result.contains(fixture.name()));
            assertTrue(result, result.contains("list_projects"));
            assertEquals(0, fixture.reads);
        }
    }

    @Test public void unavailableModelIsAnExpectedRefusalInTheEdtLog() throws Exception
    {
        java.util.List<org.eclipse.core.runtime.IStatus> records = new java.util.ArrayList<>();
        org.eclipse.core.runtime.ILogListener listener = (status, plugin) -> {
            if (status.getMessage().startsWith("Error getting metadata")) { records.add(status); }
        };
        org.eclipse.core.runtime.Platform.addLogListener(listener);
        try (var fixture = new HeadlessReadFixture())
        {
            org.mockito.Mockito.when(com.ditrix.edt.mcp.server.Activator.getDefault().getBmModelManager()).thenReturn(null);
            fixture.call(new com.ditrix.edt.mcp.server.tools.impl.GetMetadataObjectsTool(), java.util.Map.of());
            fixture.call(new com.ditrix.edt.mcp.server.tools.impl.GetMetadataDetailsTool(),
                java.util.Map.of("objectFqns", "[\"CommonModule.Код\"]"));
            assertEquals(2, records.size());
            for (var record : records)
            {
                assertEquals(record.toString(), org.eclipse.core.runtime.IStatus.INFO, record.getSeverity());
                assertNull(record.getException());
            }
        }
        finally { org.eclipse.core.runtime.Platform.removeLogListener(listener); }
    }

    @Test public void unexpectedCoreFailuresKeepTheirStackInTheEdtLog() throws Exception
    {
        var failure = new IllegalStateException("Broken native model manager");
        java.util.List<org.eclipse.core.runtime.IStatus> records = new java.util.ArrayList<>();
        org.eclipse.core.runtime.ILogListener listener = (status, plugin) -> {
            if (status.getException() == failure) { records.add(status); }
        };
        org.eclipse.core.runtime.Platform.addLogListener(listener);
        try (var fixture = new HeadlessReadFixture())
        {
            var manager = com.ditrix.edt.mcp.server.Activator.getDefault().getBmModelManager();
            org.mockito.Mockito.when(manager.getModel(fixture.project())).thenThrow(failure);
            String objects = fixture.call(new com.ditrix.edt.mcp.server.tools.impl.GetMetadataObjectsTool(), java.util.Map.of());
            String details = fixture.call(new com.ditrix.edt.mcp.server.tools.impl.GetMetadataDetailsTool(),
                java.util.Map.of("objectFqns", "[\"CommonModule.Код\"]"));
            assertTrue(objects, objects.contains("Broken native model manager"));
            assertTrue(details, details.contains("Broken native model manager"));
            assertEquals(2, records.size());
            assertTrue(records.stream().allMatch(status -> status.getSeverity() == org.eclipse.core.runtime.IStatus.ERROR));
        }
        finally { org.eclipse.core.runtime.Platform.removeLogListener(listener); }
    }

    @Test public void windowedReadsAndNestedPreparationShareOneBoundary() throws Exception
    {
        try (var fixture = new HeadlessReadFixture())
        {
            System.setProperty("eclipse.application", "org.eclipse.ui.ide.workbench");
            String name = ReadToolExecution.readOnHost(fixture.project(), "windowed outer", () ->
                ReadToolExecution.readOnHost(fixture.name(), "nested root", () -> {
                    assertEquals(1, fixture.depth);
                    return fixture.config.getCommonModules().get(0).getName();
                }));
            assertEquals("EnglishName", name);
            assertEquals(1, fixture.reads);
            assertEquals(0, fixture.depth);
        }
    }


    // ========== dispatchReadTool: one bounded retry for the EDT context-restart NPE ==========

    private final java.util.List<org.eclipse.core.runtime.IStatus> logged = new java.util.ArrayList<>();

    @After public void restoreRefusalsSink() { Refusals.setSink(null); }

    private long logged(int severity)
    {
        return logged.stream().filter(status -> status.getSeverity() == severity).count();
    }

    private static NullPointerException restartNpe()
    {
        NullPointerException npe = new NullPointerException();
        npe.setStackTrace(new StackTraceElement[] { new StackTraceElement(
            "org.eclipse.xtext.builder.clustering.CurrentDescriptions$ResourceSetAware", "getExportedObjects",
            "CurrentDescriptions.java", 1) });
        return npe;
    }

    private static String errorText(String json)
    {
        var parsed = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
        assertFalse(json, parsed.get("success").getAsBoolean());
        return parsed.get("error").getAsString();
    }

    @Test public void successfulReadNeverSettles()
    {
        Refusals.setSink(logged::add);
        String result = ReadToolExecution.dispatchReadTool("Proj", "Error test", () -> "ok",
            e -> "mapped", Runnable::run,
            new ReadToolExecution.RetrySeams((name, budget) -> { throw new AssertionError("a successful read must not settle"); },
            () -> true, ms -> true, () -> false));
        assertEquals("ok", result);
        assertTrue(logged.isEmpty());
    }

    @Test public void restartArtifactIsRetriedOnceAfterSettle()
    {
        Refusals.setSink(logged::add);
        int[] attempts = {0};
        java.util.List<String> events = new java.util.ArrayList<>();
        String result = ReadToolExecution.dispatchReadTool("Proj", "Error test", () -> {
            events.add("read");
            if (++attempts[0] == 1) { throw restartNpe(); }
            return "ok";
        }, e -> "mapped", Runnable::run, new ReadToolExecution.RetrySeams((name, budget) -> {
            events.add("settle:" + name + ":" + budget);
            return java.util.List.of();
        }, () -> true, ms -> { events.add("pause:" + ms); return true; }, () -> false));
        assertEquals("ok", result);
        assertEquals(2, attempts[0]);
        assertEquals(java.util.List.of("read", "pause:" + ReadToolExecution.RESTART_RETRY_PAUSE_MS,
            "settle:Proj:" + ReadToolExecution.RESTART_SETTLE_TIMEOUT_MS, "read"), events);
        assertEquals(750L, ReadToolExecution.RESTART_RETRY_PAUSE_MS);
        assertEquals(10_000L, ReadToolExecution.RESTART_SETTLE_TIMEOUT_MS);
        assertEquals(1, logged(org.eclipse.core.runtime.IStatus.WARNING));
        assertEquals(0, logged(org.eclipse.core.runtime.IStatus.ERROR));
    }

    @Test public void retrySettlesTheGivenProjectButNamesTheRequestedOne()
    {
        Refusals.setSink(logged::add);
        java.util.List<String> settled = new java.util.ArrayList<>();
        String result = ReadToolExecution.dispatchReadTool("Ext", "Base", "Error test", () -> {
            throw restartNpe();
        }, e -> "mapped", Runnable::run, new ReadToolExecution.RetrySeams((name, budget) -> {
            settled.add(name);
            return java.util.List.of();
        }, () -> true, ms -> true, () -> false));
        assertEquals(java.util.List.of("Base"), settled);
        String error = errorText(result);
        assertTrue(error, error.contains("'Ext'"));
        assertFalse(error, error.contains("Base"));
    }

    @Test public void emptySettleProjectFallsBackToTheRequestedProject()
    {
        Refusals.setSink(logged::add);
        java.util.List<String> settled = new java.util.ArrayList<>();
        int[] attempts = {0};
        String result = ReadToolExecution.dispatchReadTool("Ext", null, "Error test", () -> {
            if (++attempts[0] == 1) { throw restartNpe(); }
            return "ok";
        }, e -> "mapped", Runnable::run, new ReadToolExecution.RetrySeams((name, budget) -> {
            settled.add(name);
            return java.util.List.of();
        }, () -> true, ms -> true, () -> false));
        assertEquals("ok", result);
        assertEquals(java.util.List.of("Ext"), settled);
    }

    @Test public void interruptedPauseSkipsTheRetry()
    {
        Refusals.setSink(logged::add);
        int[] attempts = {0};
        String result = ReadToolExecution.dispatchReadTool("Proj", "Error test", () -> {
            attempts[0]++;
            throw restartNpe();
        }, e -> "mapped", Runnable::run,
            new ReadToolExecution.RetrySeams((name, budget) -> { throw new AssertionError("must not settle after an interrupt"); },
            () -> true, ms -> false, () -> false));
        assertEquals(1, attempts[0]);
        assertTrue(errorText(result), errorText(result).contains("Proj"));
    }

    @Test public void repeatedRestartArtifactAnswersRetryableError()
    {
        Refusals.setSink(logged::add);
        int[] attempts = {0};
        String result = ReadToolExecution.dispatchReadTool("Proj", "Error test", () -> {
            attempts[0]++;
            throw restartNpe();
        }, e -> "mapped", Runnable::run, new ReadToolExecution.RetrySeams((name, budget) -> java.util.List.of(),
            () -> true, ms -> true, () -> false));
        assertEquals(2, attempts[0]);
        String error = errorText(result);
        for (String part : new String[] { "Proj", "list_projects", "ready", "retry", "clean_project" })
        {
            assertTrue(error, error.contains(part));
        }
        assertFalse(error, error.contains("NullPointerException: null"));
        assertEquals(2, logged(org.eclipse.core.runtime.IStatus.WARNING));
        assertEquals(0, logged(org.eclipse.core.runtime.IStatus.ERROR));
    }

    @Test public void otherFailureIsNotRetriedAndUsesToolMapping()
    {
        Refusals.setSink(logged::add);
        int[] attempts = {0};
        String result = ReadToolExecution.dispatchReadTool("Proj", "Error test", () -> {
            attempts[0]++;
            throw new IllegalStateException("platform broke");
        }, e -> "mapped:" + e.getMessage(), Runnable::run,
            new ReadToolExecution.RetrySeams((name, budget) -> { throw new AssertionError("an ordinary failure must not settle"); },
            () -> true, ms -> true, () -> false));
        assertEquals("mapped:platform broke", result);
        assertEquals(1, attempts[0]);
        assertEquals(1, logged(org.eclipse.core.runtime.IStatus.ERROR));
    }

    @Test public void responseDeliveredDuringSettleSkipsTheSecondRead()
    {
        Refusals.setSink(logged::add);
        int[] attempts = {0};
        boolean[] delivered = {false};
        String result = ReadToolExecution.dispatchReadTool("Proj", "Error test", () -> {
            attempts[0]++;
            throw restartNpe();
        }, e -> "mapped", Runnable::run,
            new ReadToolExecution.RetrySeams((name, budget) -> { delivered[0] = true; return java.util.List.of(); },
            () -> true, ms -> true, () -> delivered[0]));
        assertEquals(1, attempts[0]);
        assertTrue(errorText(result), errorText(result).contains("list_projects"));
    }

    @Test public void responseDeliveredWhileSecondReadWaitsInTheUiQueueSkipsTheRead()
    {
        Refusals.setSink(logged::add);
        int[] attempts = {0};
        int[] hostRuns = {0};
        boolean[] delivered = {false};
        String result = ReadToolExecution.dispatchReadTool("Proj", "Error test", () -> {
            attempts[0]++;
            throw restartNpe();
        }, e -> "mapped", work -> {
            // The second runnable waits in the UI queue; the response is delivered meanwhile.
            if (++hostRuns[0] == 2) { delivered[0] = true; }
            work.run();
        }, new ReadToolExecution.RetrySeams((name, budget) -> java.util.List.of(), () -> true, ms -> true, () -> delivered[0]));
        assertEquals(2, hostRuns[0]);
        assertEquals(1, attempts[0]);
        String error = errorText(result);
        assertTrue(error, error.contains("list_projects"));
        assertTrue(error, error.contains("Proj"));
    }

    @Test public void secondReadRunsWhenNothingWasDeliveredInTheUiQueue()
    {
        Refusals.setSink(logged::add);
        int[] attempts = {0};
        String result = ReadToolExecution.dispatchReadTool("Proj", "Error test", () -> {
            if (++attempts[0] == 1) { throw restartNpe(); }
            return "ok";
        }, e -> "mapped", Runnable::run, new ReadToolExecution.RetrySeams((name, budget) -> java.util.List.of(),
            () -> true, ms -> true, () -> false));
        assertEquals("ok", result);
        assertEquals(2, attempts[0]);
    }

    @Test public void interruptDuringSettleSkipsTheSecondReadAndKeepsFlag()
    {
        Refusals.setSink(logged::add);
        int[] attempts = {0};
        String result;
        boolean stillInterrupted;
        try
        {
            result = ReadToolExecution.dispatchReadTool("Proj", "Error test", () -> {
                attempts[0]++;
                throw restartNpe();
            }, e -> "mapped", Runnable::run,
                new ReadToolExecution.RetrySeams((name, budget) -> { Thread.currentThread().interrupt(); return java.util.List.of(); },
                () -> true, ms -> true, () -> false));
            stillInterrupted = Thread.currentThread().isInterrupted();
        }
        finally
        {
            Thread.interrupted();
        }
        assertEquals(1, attempts[0]);
        assertTrue(errorText(result), errorText(result).contains("Proj"));
        assertTrue(stillInterrupted);
    }

    @Test public void refusalIsNotRetried()
    {
        Refusals.setSink(logged::add);
        int[] attempts = {0};
        String result = ReadToolExecution.dispatchReadTool("Proj", "Error test", () -> {
            attempts[0]++;
            throw Refusals.state("not allowed");
        }, e -> "mapped", Runnable::run,
            new ReadToolExecution.RetrySeams((name, budget) -> { throw new AssertionError("a refusal must not settle"); },
                () -> true, ms -> true, () -> false));
        assertEquals("mapped", result);
        assertEquals(1, attempts[0]);
        assertEquals(1, logged(org.eclipse.core.runtime.IStatus.INFO));
        assertEquals(0, logged(org.eclipse.core.runtime.IStatus.ERROR));
    }

    @Test public void noWaitWhenWaitingIsNotAllowed()
    {
        Refusals.setSink(logged::add);
        int[] attempts = {0};
        String result = ReadToolExecution.dispatchReadTool("Proj", "Error test", () -> {
            attempts[0]++;
            throw restartNpe();
        }, e -> "mapped", Runnable::run,
            new ReadToolExecution.RetrySeams((name, budget) -> { throw new AssertionError("must not wait on the UI thread"); },
            () -> false, ms -> true, () -> false));
        assertEquals(1, attempts[0]);
        assertTrue(errorText(result), errorText(result).contains("Proj"));
        assertEquals(1, logged(org.eclipse.core.runtime.IStatus.WARNING));
    }
    private static NullPointerException stacklessNpe()
    {
        NullPointerException failure = new NullPointerException();
        failure.setStackTrace(new StackTraceElement[0]);
        return failure;
    }

    @Test
    public void stacklessNpeWithEvidenceRetriesOffHostAndEmitsResolvedWarning()
    {
        Refusals.setSink(logged::add);
        int[] attempts = {0};
        boolean[] onHost = {false};
        java.util.List<String> scopes = new java.util.ArrayList<>();
        String result = ReadToolExecution.dispatchReadTool("Ext", "Base", //$NON-NLS-1$ //$NON-NLS-2$
            "Error test", () -> { //$NON-NLS-1$
            if (++attempts[0] == 1) { throw stacklessNpe(); }
            return "ok"; //$NON-NLS-1$
        }, e -> "mapped", work -> { //$NON-NLS-1$
            onHost[0] = true;
            try { work.run(); }
            finally { onHost[0] = false; }
        }, new ReadToolExecution.RetrySeams((name, budget) -> {
            scopes.add(name);
            return java.util.List.of();
        }, () -> true, ms -> true, () -> false, name -> {
            assertFalse(onHost[0]);
            assertEquals(1, attempts[0]);
            assertTrue(logged.isEmpty());
            scopes.add(name);
            return "Base".equals(name) ? "lifecycle STARTED 7 ms ago" : null; //$NON-NLS-1$ //$NON-NLS-2$
        }));
        assertEquals("ok", result); //$NON-NLS-1$
        assertEquals(2, attempts[0]);
        assertEquals(java.util.List.of("Ext", "Base", "Base"), scopes); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(1, logged(org.eclipse.core.runtime.IStatus.WARNING));
        assertEquals(0, logged(org.eclipse.core.runtime.IStatus.ERROR));
        assertTrue(logged.get(0).getMessage().contains("stackless NPE recognised by restart evidence")); //$NON-NLS-1$
        assertTrue(logged.get(0).getMessage().contains("STARTED 7 ms ago")); //$NON-NLS-1$
    }

    @Test
    public void repeatedStacklessNpeWithEvidenceAnswersRestartingError()
    {
        Refusals.setSink(logged::add);
        int[] attempts = {0};
        String result = ReadToolExecution.dispatchReadTool("Ext", "Base", //$NON-NLS-1$ //$NON-NLS-2$
            "Error test", () -> { //$NON-NLS-1$
            attempts[0]++;
            throw stacklessNpe();
        }, e -> "mapped", Runnable::run, new ReadToolExecution.RetrySeams((name, budget) -> java.util.List.of(), //$NON-NLS-1$
            () -> true, ms -> true, () -> false, name -> "lifecycle STARTED 7 ms ago")); //$NON-NLS-1$
        assertEquals(2, attempts[0]);
        String error = errorText(result);
        assertTrue(error, error.contains("'Ext'")); //$NON-NLS-1$
        assertTrue(error, error.contains("list_projects")); //$NON-NLS-1$
        assertEquals(2, logged(org.eclipse.core.runtime.IStatus.WARNING));
        assertEquals(0, logged(org.eclipse.core.runtime.IStatus.ERROR));
    }

    @Test
    public void retryKeepsFirstLifecycleEvidenceAfterTheEventExpires()
    {
        Refusals.setSink(logged::add);
        var now = new java.util.concurrent.atomic.AtomicLong(1_000L);
        try (var journal = new ProjectRestartEvidence(now::get))
        {
            journal.record(RestartEvidenceTestSupport.context("Base"), //$NON-NLS-1$
                com._1c.g5.v8.dt.lifecycle.ServiceState.STARTED);
            now.addAndGet(5_000L);
            String firstEvidence = journal.evidence("Base"); //$NON-NLS-1$
            assertTrue(firstEvidence, firstEvidence.contains("STARTED 5000 ms ago")); //$NON-NLS-1$
            String retainedEvidence = "retained from the first attempt (event age at first attempt): " //$NON-NLS-1$
                + firstEvidence;
            int[] attempts = {0};
            String result = ReadToolExecution.dispatchReadTool("Ext", "Base", //$NON-NLS-1$ //$NON-NLS-2$
                "Error test", () -> { //$NON-NLS-1$
                    var failure = stacklessNpe();
                    if (++attempts[0] == 2)
                    {
                        assertNull(journal.evidence("Base")); //$NON-NLS-1$
                        assertEquals(retainedEvidence, PlatformFailures.restartReason(failure, "Ext")); //$NON-NLS-1$
                    }
                    throw failure;
                }, e -> "mapped", Runnable::run, new ReadToolExecution.RetrySeams((name, budget) -> { //$NON-NLS-1$
                    now.addAndGet(budget);
                    return java.util.List.of();
                }, () -> true, ms -> { now.addAndGet(ms); return true; }, () -> false, journal::evidence));
            assertEquals(2, attempts[0]);
            assertEquals(16_750L, now.get());
            assertTrue(errorText(result), errorText(result).contains("list_projects")); //$NON-NLS-1$
            assertTrue(errorText(result), errorText(result).contains("'Ext'")); //$NON-NLS-1$
            assertEquals(2, logged(org.eclipse.core.runtime.IStatus.WARNING));
            assertEquals(0, logged(org.eclipse.core.runtime.IStatus.ERROR));
            assertTrue(logged.get(0).getMessage().endsWith(firstEvidence));
            assertTrue(logged.get(1).getMessage().endsWith(retainedEvidence));

            // The retained reason belongs only to that retry, never to a later invocation.
            logged.clear();
            attempts[0] = 0;
            result = ReadToolExecution.dispatchReadTool("Ext", "Base", //$NON-NLS-1$ //$NON-NLS-2$
                "Error test", () -> { attempts[0]++; throw stacklessNpe(); }, //$NON-NLS-1$
                e -> "mapped", Runnable::run, new ReadToolExecution.RetrySeams(//$NON-NLS-1$
                (name, budget) -> { throw new AssertionError("must not settle without evidence"); }, //$NON-NLS-1$
                () -> true, ms -> { throw new AssertionError("must not pause"); }, //$NON-NLS-1$
                () -> false, journal::evidence));
            assertEquals("mapped", result); //$NON-NLS-1$
            assertEquals(1, attempts[0]);
            assertEquals(1, logged(org.eclipse.core.runtime.IStatus.ERROR));
            assertEquals(0, logged(org.eclipse.core.runtime.IStatus.WARNING));
            assertNull(ProjectRestartEvidence.inReadScope("Ext", name -> null)); //$NON-NLS-1$
        }
    }

    @Test
    public void retryPrefersANewLifecycleEventToTheFirstEvidence()
    {
        Refusals.setSink(logged::add);
        var now = new java.util.concurrent.atomic.AtomicLong(1_000L);
        try (var journal = new ProjectRestartEvidence(now::get))
        {
            var base = RestartEvidenceTestSupport.context("Base"); //$NON-NLS-1$
            journal.record(base, com._1c.g5.v8.dt.lifecycle.ServiceState.STARTED);
            now.addAndGet(5_000L);
            int[] attempts = {0};
            String result = ReadToolExecution.dispatchReadTool("Ext", "Base", //$NON-NLS-1$ //$NON-NLS-2$
                "Error test", () -> { //$NON-NLS-1$
                    var failure = stacklessNpe();
                    if (++attempts[0] == 2)
                    {
                        assertEquals(journal.evidence("Base"), //$NON-NLS-1$
                            PlatformFailures.restartReason(failure, "Ext")); //$NON-NLS-1$
                    }
                    throw failure;
                }, e -> "mapped", Runnable::run, new ReadToolExecution.RetrySeams((name, budget) -> { //$NON-NLS-1$
                    now.addAndGet(budget);
                    journal.record(base, com._1c.g5.v8.dt.lifecycle.ServiceState.STOPPED);
                    return java.util.List.of();
                }, () -> true, ms -> { now.addAndGet(ms); return true; }, () -> false, journal::evidence));
            assertEquals(2, attempts[0]);
            assertTrue(errorText(result), errorText(result).contains("list_projects")); //$NON-NLS-1$
            assertEquals(2, logged(org.eclipse.core.runtime.IStatus.WARNING));
            assertEquals(0, logged(org.eclipse.core.runtime.IStatus.ERROR));
            assertTrue(logged.get(0).getMessage().endsWith("STARTED 5000 ms ago")); //$NON-NLS-1$
            assertTrue(logged.get(1).getMessage().endsWith("STOPPED 0 ms ago")); //$NON-NLS-1$
        }
    }

    @Test
    public void signatureOnlyFirstFailureCannotSupplyLifecycleEvidenceForAStacklessRetry()
    {
        Refusals.setSink(logged::add);
        int[] attempts = {0};
        String result = ReadToolExecution.dispatchReadTool("Proj", "Proj", //$NON-NLS-1$ //$NON-NLS-2$
            "Error test", () -> { //$NON-NLS-1$
                if (++attempts[0] == 1) { throw restartNpe(); }
                throw stacklessNpe();
            }, e -> "mapped", Runnable::run, new ReadToolExecution.RetrySeams((name, budget) -> java.util.List.of(), //$NON-NLS-1$
            () -> true, ms -> true, () -> false, name -> null));
        assertEquals("mapped", result); //$NON-NLS-1$
        assertEquals(2, attempts[0]);
        assertEquals(1, logged(org.eclipse.core.runtime.IStatus.WARNING));
        assertEquals(1, logged(org.eclipse.core.runtime.IStatus.ERROR));
    }

    @Test
    public void retainedLifecycleEvidenceCannotDemoteAnOrdinaryRetryFailure()
    {
        Refusals.setSink(logged::add);
        int[] attempts = {0};
        String result = ReadToolExecution.dispatchReadTool("Proj", "Proj", //$NON-NLS-1$ //$NON-NLS-2$
            "Error test", () -> { //$NON-NLS-1$
                if (++attempts[0] == 1) { throw stacklessNpe(); }
                throw new NullPointerException("ordinary failure"); //$NON-NLS-1$
            }, e -> "mapped", Runnable::run, new ReadToolExecution.RetrySeams((name, budget) -> java.util.List.of(), //$NON-NLS-1$
            () -> true, ms -> true, () -> false,
            name -> attempts[0] == 1 ? "lifecycle STARTED 5000 ms ago" : null)); //$NON-NLS-1$
        assertEquals("mapped", result); //$NON-NLS-1$
        assertEquals(2, attempts[0]);
        assertEquals(1, logged(org.eclipse.core.runtime.IStatus.WARNING));
        assertEquals(1, logged(org.eclipse.core.runtime.IStatus.ERROR));
    }

    @Test
    public void stacklessNpeWithoutEvidenceIsMappedAndLoggedAtErrorWithoutRetry()
    {
        Refusals.setSink(logged::add);
        int[] attempts = {0};
        String result = ReadToolExecution.dispatchReadTool("Proj", null, //$NON-NLS-1$
            "Error test", () -> { //$NON-NLS-1$
            attempts[0]++;
            throw stacklessNpe();
        }, e -> "mapped", Runnable::run, new ReadToolExecution.RetrySeams(//$NON-NLS-1$
            (name, budget) -> { throw new AssertionError("must not settle"); }, //$NON-NLS-1$
            () -> true, ms -> true, () -> false, name -> {
                assertEquals("Proj", name); //$NON-NLS-1$
                return null;
            }));
        assertEquals("mapped", result); //$NON-NLS-1$
        assertEquals(1, attempts[0]);
        assertEquals(1, logged(org.eclipse.core.runtime.IStatus.ERROR));
        assertEquals(0, logged(org.eclipse.core.runtime.IStatus.WARNING));
    }

    @Test
    public void ordinaryNpeIsNeverRetriedEvenWhenEvidenceWouldBePositive()
    {
        Refusals.setSink(logged::add);
        int[] attempts = {0};
        int[] evidenceCalls = {0};
        String result = ReadToolExecution.dispatchReadTool("Proj", "Proj", //$NON-NLS-1$ //$NON-NLS-2$
            "Error test", () -> { //$NON-NLS-1$
            attempts[0]++;
            throw new NullPointerException();
        }, e -> "mapped", Runnable::run, new ReadToolExecution.RetrySeams(//$NON-NLS-1$
            (name, budget) -> { throw new AssertionError("must not settle"); }, //$NON-NLS-1$
            () -> true, ms -> true, () -> false,
            name -> {
                evidenceCalls[0]++;
                return "STARTED 7 ms ago"; //$NON-NLS-1$
            }));
        assertEquals("mapped", result); //$NON-NLS-1$
        assertEquals(1, attempts[0]);
        assertEquals(0, evidenceCalls[0]);
        assertEquals(1, logged(org.eclipse.core.runtime.IStatus.ERROR));
    }

    @Test
    public void nestedDispatcherCannotBorrowAnEnclosingReadsEvidence()
    {
        Refusals.setSink(logged::add);
        int[] attempts = {0};
        String result = ProjectRestartEvidence.withReadEvidence(name -> "outer event", () -> //$NON-NLS-1$
            ReadToolExecution.dispatchReadTool("Other", "OtherBase", //$NON-NLS-1$ //$NON-NLS-2$
                "Error test", () -> { //$NON-NLS-1$
                    attempts[0]++;
                    throw stacklessNpe();
                }, e -> "mapped", Runnable::run, new ReadToolExecution.RetrySeams(//$NON-NLS-1$
                (name, budget) -> { throw new AssertionError("must not settle"); }, //$NON-NLS-1$
                () -> true, ms -> true, () -> false, name -> null)));
        assertEquals("mapped", result); //$NON-NLS-1$
        assertEquals(1, attempts[0]);
        assertEquals(1, logged(org.eclipse.core.runtime.IStatus.ERROR));
        assertEquals(0, logged(org.eclipse.core.runtime.IStatus.WARNING));
    }

}
