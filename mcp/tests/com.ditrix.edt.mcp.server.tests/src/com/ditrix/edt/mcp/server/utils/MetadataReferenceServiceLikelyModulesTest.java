/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.impl.ResourceImpl;
import org.eclipse.xtext.resource.IReferenceDescription;
import org.eclipse.xtext.resource.IResourceDescription;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.util.IAcceptor;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.BmLockWaitInterruptedException;
import com._1c.g5.v8.bm.core.BmLockWaitTimeoutException;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.bm.xtext.IResourceDescriptionRepository;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.PluginLog;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService.Progress;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService.ReferenceCollector;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.ProjectState;

/** Issue #1651: a budget that ends before the walk reaches a referring module must not answer 0 references. */
public class MetadataReferenceServiceLikelyModulesTest
{
    private static final String FQN = "CommonModule.Calc"; //$NON-NLS-1$
    private static final URI USER_1 = module("User1"); //$NON-NLS-1$
    private static final URI USER_2 = module("User2"); //$NON-NLS-1$

    private final AtomicLong now = new AtomicLong();
    private final List<String> walks = new ArrayList<>();
    private final CommonModule target = commonModule();
    private Runnable fullWalk = () -> { };
    private Runnable afterReferences = () -> { };
    /** The places in each referring module that refer to the target. */
    private List<String> places = List.of("/0"); //$NON-NLS-1$
    /** What a loaded module answers for the line of a place. */
    private int line = 7;
    private final IResourceServiceProvider provider = mock(IResourceServiceProvider.class);

    /** A full walk over 1000 unrelated modules at 10 ms each before the two that refer to the target. */
    private final BslReferenceSearch.Finder finder = new BslReferenceSearch.Finder()
    {
        @Override
        public void findReferences(Iterable<URI> targets, Iterable<URI> sources,
            IAcceptor<IReferenceDescription> acceptor, IProgressMonitor monitor)
        {
            walks.add("scoped " + sources); //$NON-NLS-1$
            sources.forEach(source -> refer(source, acceptor));
        }

        @Override
        public void findAllReferences(Iterable<URI> targets, IAcceptor<IReferenceDescription> acceptor,
            IProgressMonitor monitor)
        {
            walks.add("all"); //$NON-NLS-1$
            fullWalk.run();
            for (int i = 0; i < 1000; i++)
            {
                if (monitor.isCanceled())
                {
                    throw new OperationCanceledException();
                }
                now.addAndGet(10_000_000L);
            }
            refer(USER_1, acceptor);
            refer(USER_2, acceptor);
            afterReferences.run();
        }

        private void refer(URI source, IAcceptor<IReferenceDescription> acceptor)
        {
            for (String place : places)
            {
                IReferenceDescription description = mock(IReferenceDescription.class);
                when(description.getSourceEObjectUri()).thenReturn(source.appendFragment(place));
                acceptor.accept(description);
            }
        }
    };

    private static URI module(String name)
    {
        return URI.createPlatformResourceURI("/Shop/src/CommonModules/" + name + "/Module.bsl", true); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static CommonModule commonModule()
    {
        CommonModule module = MdClassFactory.eINSTANCE.createCommonModule();
        module.setName("Calc"); //$NON-NLS-1$
        new ResourceImpl(URI.createURI("bm://Shop/CommonModule.Calc")).getContents().add(module); //$NON-NLS-1$
        return module;
    }

    private void indexUses(URI... modules)
    {
        List<IResourceDescription> uses = new ArrayList<>();
        for (URI module : modules)
        {
            IResourceDescription description = mock(IResourceDescription.class);
            when(description.getURI()).thenReturn(module);
            uses.add(description);
        }
        IResourceDescriptionRepository repository = mock(IResourceDescriptionRepository.class);
        when(repository.getResourceDescriptionsByImportedName(
            org.mockito.ArgumentMatchers.eq(LikelyReferrers.usedName("Shop", "Calc")), //$NON-NLS-1$ //$NON-NLS-2$
            org.mockito.ArgumentMatchers.any(IProject.class))).thenReturn(uses);
        when(provider.get(IResourceDescriptionRepository.class)).thenReturn(repository);
    }

    private ReferenceCollector search(ReferenceSearchBound bound) throws Exception
    {
        return search(bound, mock(IBmModel.class), false);
    }

    private ReferenceCollector search(ReferenceSearchBound bound, IBmModel model, boolean codeAfterRead)
        throws Exception
    {
        IProject shop = project("Shop"); //$NON-NLS-1$
        when(shop.exists()).thenReturn(codeAfterRead); // The per-module read opens the model of an existing project.
        ReferenceCollector collector = new ReferenceCollector(shop, model, (IBmObject)target, bound.limit(), bound)
            {
                @Override
                int resolveLine(URI sourceUri)
                {
                    return line;
                }
            };
        Map<String, ProjectState> readiness = new LinkedHashMap<>();
        readiness.put("Shop", ProjectState.READY); //$NON-NLS-1$
        var scope = MetadataReferenceServiceScanGapTest.snapshot(readiness);
        collector.codeAfterRead = codeAfterRead;
        collector.collectBslReferences((IBmObject)target, () -> new BslReferenceSearch(provider, finder),
            searched -> scope);
        if (codeAfterRead)
        {
            collector.searchCode();
        }
        return collector;
    }

    @Test
    public void aBudgetThatEndsInTheFullWalkKeepsTheModulesThatUseTheModuleByName() throws Exception
    {
        indexUses(USER_1, USER_2);
        ReferenceSearchBound bound = ReferenceSearchBound.of(20, 45_000L / 10, now::get);

        String report = MetadataReferenceService.formatOutput(FQN, search(bound));

        assertEquals(List.of("scoped [" + USER_1 + ", " + USER_2 + "]", "all"), walks); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(ReferenceSearchBound.StopReason.TIME_BUDGET, bound.stopReason());
        assertTrue(report, report.contains("**References shown:** 2\n")); //$NON-NLS-1$
        assertTrue(report, report.contains(MetadataReferenceService.timeBudgetStopNote(4_500L, 2)));
        assertTrue(report, report.contains("- CommonModule.User1 Module [Line 7]\n")); //$NON-NLS-1$
        assertTrue(report, report.contains("- CommonModule.User2 Module [Line 7]\n")); //$NON-NLS-1$
    }

    @Test
    public void theFullWalkAddsWhatTheUsedNamesMissAndRepeatsNothing() throws Exception
    {
        indexUses(USER_1);
        ReferenceSearchBound bound = ReferenceSearchBound.of(20, 60_000L, now::get);

        String report = MetadataReferenceService.formatOutput(FQN, search(bound));

        assertEquals(List.of("scoped [" + USER_1 + "]", "all"), walks); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(bound.isStopped());
        assertTrue(report, report.contains("**Total references found:** 2\n")); //$NON-NLS-1$
    }

    @Test
    public void anIndexWithoutTheRepositoryIsSearchedByTheFullWalkAlone() throws Exception
    {
        String report = MetadataReferenceService.formatOutput(FQN,
            search(ReferenceSearchBound.of(20, 60_000L, now::get)));

        assertEquals(List.of("all"), walks); //$NON-NLS-1$
        assertTrue(report, report.contains("**Total references found:** 2\n")); //$NON-NLS-1$
    }

    @Test
    public void aCancelledSearchStopsAndSaysSo() throws Exception
    {
        ReferenceSearchBound bound =
            ReferenceSearchBound.of(20, 60_000L, now::get, () -> now.get() >= 50_000_000L);

        String report = MetadataReferenceService.formatOutput(FQN, search(bound));

        assertEquals(50_000_000L, now.get());
        assertEquals(ReferenceSearchBound.StopReason.CANCELLED, bound.stopReason());
        assertTrue(report, report.contains("**References shown:** 0\n")); //$NON-NLS-1$
        assertTrue(report, report.contains("**Search stopped early:** it was cancelled, so more references may exist")); //$NON-NLS-1$
        assertFalse(report, report.contains("time budget")); //$NON-NLS-1$
    }

    /** The interrupt of a cancellation can end the walk by an exception before the bound is polled again. */
    @Test
    public void aCancellationThatInterruptsTheWalkKeepsTheRowsFound() throws Exception
    {
        indexUses(USER_1);
        AtomicBoolean cancelled = new AtomicBoolean();
        fullWalk = () -> {
            cancelled.set(true);
            throw new IllegalStateException("The read failed", //$NON-NLS-1$
                new BmLockWaitInterruptedException("Received interruption signal")); //$NON-NLS-1$
        };

        ReferenceCollector collector;
        try (PluginLog errors = PluginLog.of(status -> status.getSeverity() == IStatus.ERROR))
        {
            collector = search(ReferenceSearchBound.of(20, 60_000L, now::get, cancelled::get));
            assertEquals(List.of(), errors.records());
        }

        String report = MetadataReferenceService.formatOutput(FQN, collector);
        assertTrue(report, report.contains("**References shown:** 1\n\n" + MetadataReferenceService.cancelStopNote(false))); //$NON-NLS-1$
        assertTrue(report, report.contains("- CommonModule.User1 Module [Line 7]\n")); //$NON-NLS-1$
        assertFalse(report, report.contains("**Scan incomplete:**")); //$NON-NLS-1$
    }

    /** A failure that only races with the cancellation stays a failure: logged with its trace, scan incomplete. */
    @Test
    public void aFailureThatRacesWithTheCancellationIsLoggedAndMarksTheScanIncomplete() throws Exception
    {
        indexUses(USER_1);
        AtomicBoolean cancelled = new AtomicBoolean();
        NullPointerException failure = new NullPointerException("finder"); //$NON-NLS-1$
        fullWalk = () -> {
            cancelled.set(true);
            throw failure;
        };

        ReferenceCollector collector;
        try (PluginLog errors = PluginLog.of(status -> status.getSeverity() == IStatus.ERROR))
        {
            collector = search(ReferenceSearchBound.of(20, 60_000L, now::get, cancelled::get));
            assertEquals(1, errors.records().size());
            assertEquals("Error finding BSL references", errors.records().get(0).getMessage()); //$NON-NLS-1$
            assertSame(failure, errors.records().get(0).getException());
        }

        assertFalse(collector.isBslScanComplete());
        String report = MetadataReferenceService.formatOutput(FQN, collector);
        assertTrue(report, report.contains("**References shown:** 1\n\n" + MetadataReferenceService.cancelStopNote(false))); //$NON-NLS-1$
        assertTrue(report, report.contains(MetadataReferenceService.genericIncompleteScanNote(FQN)));
        assertTrue(report, report.contains("- CommonModule.User1 Module [Line 7]\n")); //$NON-NLS-1$
    }

    /** The same race in the model read of the metadata steps, through the whole search. */
    @Test
    public void aFailureOfTheModelReadThatRacesWithTheCancellationIsLoggedAndMarksTheScanIncomplete() throws Exception
    {
        assertModelReadFailure(new NullPointerException("read"), true); //$NON-NLS-1$
        assertModelReadFailure(new BmLockWaitInterruptedException("Received interruption signal"), false); //$NON-NLS-1$
    }

    private void assertModelReadFailure(RuntimeException failure, boolean reported) throws Exception
    {
        AtomicBoolean cancelled = new AtomicBoolean();
        try (HeadlessReadFixture fixture = new HeadlessReadFixture();
            PluginLog errors = PluginLog.of(status -> status.getSeverity() == IStatus.ERROR))
        {
            when(fixture.model.executeReadonlyTask(any(ReferenceCollector.class), anyBoolean())).thenAnswer(call -> {
                cancelled.set(true);
                throw failure;
            });
            String report = new MetadataReferenceService().findReferences(fixture.name(), "CommonModule.EnglishName", //$NON-NLS-1$
                ReferenceSearchBound.of(20, 60_000L, now::get, cancelled::get), MetadataReferenceService.Scope.ALL,
                false, new Progress());

            assertTrue(report, report.contains("**References shown:** 0\n\n" //$NON-NLS-1$
                + MetadataReferenceService.cancelStopNote(false)));
            assertEquals(report, reported, report.contains("**Scan incomplete:**")); //$NON-NLS-1$
            assertEquals(reported ? List.of(failure) : List.of(),
                errors.records().stream().map(IStatus::getException).toList());
        }
    }

    /** With every parse slot held, the lines wait only until the budget ends; the module stays as a row. */
    @Test(timeout = 60_000)
    public void aBudgetThatEndsWhileEveryParseSlotIsHeldKeepsTheModuleWithoutItsLine() throws Exception
    {
        indexUses(USER_1);
        IBmModel model = mock(IBmModel.class);
        when(model.executeReadonlyTask(any())).thenAnswer(
            call -> ((IBmTask<?>)call.getArgument(0)).execute(null, null));
        ReferenceSearchBound bound = ReferenceSearchBound.of(20, 50L, now::get);
        AtomicReference<String> report = new AtomicReference<>();
        Thread caller = new Thread(() -> {
            try
            {
                report.set(MetadataReferenceService.formatOutput(FQN, search(bound, model, true)));
            }
            catch (Exception e)
            {
                report.set(e.toString());
            }
        });
        ReadToolExecution.PARSE_SLOTS.acquire(ReadToolExecution.HEAVY_PARSE_SLOTS);
        try
        {
            caller.start();
            // The clock stands still until the parse waits for a slot, so the budget cannot end earlier.
            while (!ReadToolExecution.PARSE_SLOTS.hasQueuedThreads() && caller.isAlive())
            {
                Thread.onSpinWait();
            }
            now.set(TimeUnit.MINUTES.toNanos(1));
            caller.join(10_000);
            assertFalse("the report waits for a parse slot", caller.isAlive()); //$NON-NLS-1$
        }
        finally
        {
            ReadToolExecution.PARSE_SLOTS.release(ReadToolExecution.HEAVY_PARSE_SLOTS);
            caller.interrupt();
        }

        assertTrue(report.get(), report.get().contains("**References shown:** 1\n")); //$NON-NLS-1$
        assertTrue(report.get(), report.get().contains("- CommonModule.User1 Module [line not resolved]\n")); //$NON-NLS-1$
        assertEquals(ReferenceSearchBound.StopReason.TIME_BUDGET, bound.stopReason());
    }

    /** A failed read of one module's lines leaves its places uncounted, so the report claims no total. */
    @Test(timeout = 60_000)
    public void aFailedLineReadKeepsTheModuleWithoutALineAndClaimsNoTotal() throws Exception
    {
        places = List.of("/0/@methods.0", "/0/@methods.1"); //$NON-NLS-1$ //$NON-NLS-2$
        indexUses(USER_1, USER_2);
        AtomicBoolean failed = new AtomicBoolean();
        String report;
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            when(Activator.getDefault().getBmModelManager().getModel(any(IProject.class))).thenReturn(fixture.model);
            doAnswer(call -> {
                IBmTask<?> task = call.getArgument(0);
                if ("Read reference lines".equals(task.getName()) && !failed.getAndSet(true)) //$NON-NLS-1$
                {
                    throw new BmLockWaitTimeoutException("locked"); //$NON-NLS-1$
                }
                return task.execute(null, null);
            }).when(fixture.model).executeReadonlyTask(any());
            report = MetadataReferenceService.formatOutput(FQN,
                search(ReferenceSearchBound.of(20, 60_000L, now::get), fixture.model, true));
        }

        assertTrue(failed.get());
        assertTrue(report, report.contains("**References shown:** 2\n\n" //$NON-NLS-1$
            + MetadataReferenceService.unresolvedLinesNote(60_000L, true)));
        assertFalse(report, report.contains("Total references found")); //$NON-NLS-1$
        assertTrue(report, report.contains("**Lines not resolved:** not every line could be read (a read that failed is " //$NON-NLS-1$
            + "in the EDT log). A module marked 'line not resolved' refers to the object, possibly more than once, " //$NON-NLS-1$
            + "so the number of references is unknown.")); //$NON-NLS-1$
        assertTrue(report, report.contains("- CommonModule.User1 Module [line not resolved]\n")); //$NON-NLS-1$
        assertTrue("the next module is still read: " + report, //$NON-NLS-1$
            report.contains("- CommonModule.User2 Module [Line 7]\n")); //$NON-NLS-1$
    }

    /** Places on one line are one row, so more of them than the limit still give a complete total. */
    @Test
    public void placesThatShareALineDoNotUseUpTheLimit() throws Exception
    {
        places = List.of("/0/@methods.0", "/0/@methods.1", "/0/@methods.2", "/0/@methods.3"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        String report = MetadataReferenceService.formatOutput(FQN,
            search(ReferenceSearchBound.of(2, 60_000L, now::get)));

        assertTrue(report, report.contains("**Total references found:** 2\n")); //$NON-NLS-1$
        assertFalse(report, report.contains("not resolved")); //$NON-NLS-1$
    }

    /** A loaded module that has no line for its places is the same case as a read that failed. */
    @Test
    public void placesWithoutALineInALoadedModuleClaimNoTotal() throws Exception
    {
        places = List.of("/0/@methods.0", "/0/@methods.1"); //$NON-NLS-1$ //$NON-NLS-2$
        line = 0;
        indexUses(USER_1);

        String report = MetadataReferenceService.formatOutput(FQN,
            search(ReferenceSearchBound.of(20, 60_000L, now::get)));

        assertTrue(report, report.contains("**References shown:** 2\n\n" //$NON-NLS-1$
            + MetadataReferenceService.unresolvedLinesNote(60_000L, true)));
        assertFalse(report, report.contains("Total references found")); //$NON-NLS-1$
        assertTrue(report, report.contains("- CommonModule.User1 Module [line not resolved]\n")); //$NON-NLS-1$
        assertTrue(report, report.contains("- CommonModule.User2 Module [line not resolved]\n")); //$NON-NLS-1$
    }

    @Test
    public void aCancellationBeforeTheLinesAreReadNamesTheModulesAndNoBudget() throws Exception
    {
        AtomicBoolean cancelled = new AtomicBoolean();
        afterReferences = () -> cancelled.set(true);

        String report = MetadataReferenceService.formatOutput(FQN,
            search(ReferenceSearchBound.of(20, 60_000L, now::get, cancelled::get)));

        assertTrue(report, report.contains("**References shown:** 2\n\n" + MetadataReferenceService.cancelStopNote(true))); //$NON-NLS-1$
        assertTrue(report, report.contains("- CommonModule.User1 Module [line not resolved]\n")); //$NON-NLS-1$
        assertFalse(report, report.contains("time budget")); //$NON-NLS-1$
    }

    /** The lookups for every pair of projects poll the bound: one that ran out starts no other lookup. */
    @Test
    public void aBudgetThatEndsInALookupStartsNoOther() throws Exception
    {
        IResourceDescriptionRepository repository = mock(IResourceDescriptionRepository.class);
        ReferenceSearchBound bound = ReferenceSearchBound.of(20, 1_000L, now::get);
        List<String> lookups = new ArrayList<>();
        when(repository.getResourceDescriptionsByImportedName(any(),
            any())).thenAnswer(call -> {
                lookups.add(((IProject)call.getArgument(1)).getName());
                now.addAndGet(1_000_000_000L);
                return List.of();
            });

        assertThrows(OperationCanceledException.class, () -> LikelyReferrers.of(repository, "Calc", //$NON-NLS-1$
            List.of(project("Shop"), project("Shop.ext")), bound.monitor(() -> 0))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(List.of("Shop"), lookups); //$NON-NLS-1$
        assertEquals(ReferenceSearchBound.StopReason.TIME_BUDGET, bound.stopReason());

        now.set(0);
        when(provider.get(IResourceDescriptionRepository.class)).thenReturn(repository);
        ReferenceSearchBound whole = ReferenceSearchBound.of(20, 1_000L, now::get);
        String report = MetadataReferenceService.formatOutput(FQN, search(whole));
        assertEquals("the full walk does not start either", List.of(), walks); //$NON-NLS-1$
        assertTrue(report, report.contains(MetadataReferenceService.timeBudgetStopNote(1_000L, 0)));
    }

    private static IProject project(String name)
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(name);
        return project;
    }

    @Test
    public void theProgressReportListsTheRowsFoundSoFarAndClaimsNoTotal() throws Exception
    {
        Progress progress = new Progress();
        assertEquals("# References to CommonModule.Calc\n\n**References found so far:** 0\n\nNOTE\n\n" //$NON-NLS-1$
            + "No references found yet.\n", progress.report(FQN, "NOTE")); //$NON-NLS-1$ //$NON-NLS-2$

        indexUses(USER_1);
        progress.collector.set(search(ReferenceSearchBound.of(20, 4_500L, now::get)));

        String report = progress.report(FQN, "NOTE"); //$NON-NLS-1$
        assertTrue(report, report.startsWith("# References to CommonModule.Calc\n\n**References found so far:** 1\n\nNOTE\n\n")); //$NON-NLS-1$
        assertTrue(report, report.contains("- CommonModule.User1 Module [Line 7]\n")); //$NON-NLS-1$
        assertFalse(report, report.contains("Total")); //$NON-NLS-1$
    }

    @Test
    public void theUsedNameIsTheLowerCaseUriOfTheModuleTextWithoutItsExtension()
    {
        assertEquals(List.of("platform:/resource/shop/src/commonmodules/calc/module"), //$NON-NLS-1$
            LikelyReferrers.usedName("Shop", "Calc").getSegments()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of("platform:/resource/shop/src/commonmodules/\u043e\u0431\u0449\u0438\u0439/module"), //$NON-NLS-1$
            LikelyReferrers.usedName("Shop", "\u041e\u0431\u0449\u0438\u0439").getSegments()); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
